package ch.benedict.m321.batch.message;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import ch.benedict.m321.batch.rabbit.RabbitConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/**
 * Empfaengt Nachrichtenpakete aus chat.persist, schreibt sie gebuendelt in PostgreSQL
 * und bestaetigt sie erst nach dem Commit per manuellem ACK.
 * Unlesbare Nachrichten gehen sofort an chat.dlq; bei einem voruebergehenden Datenbankausfall
 * wiederholt der Listener den Schreibversuch mit Pause, ohne Nachrichten zu verlieren.
 */
@Component
public class BatchMessageListener {

    private static final Logger log = LoggerFactory.getLogger(BatchMessageListener.class);

    private final ObjectMapper objectMapper;
    private final MessageBatchRepository repository;
    private final int dbRetryAttempts;
    private final long dbRetryDelayMs;

    /**
     * Verbindet den Batch-Listener mit JSON-Parser, Repository und den Retry-Grenzen fuer DB-Ausfaelle.
     */
    public BatchMessageListener(
            ObjectMapper objectMapper,
            MessageBatchRepository repository,
            @Value("${app.batch.db-retry-attempts:30}") int dbRetryAttempts,
            @Value("${app.batch.db-retry-delay-ms:2000}") long dbRetryDelayMs) {
        this.objectMapper = objectMapper;
        this.repository = repository;
        this.dbRetryAttempts = dbRetryAttempts;
        this.dbRetryDelayMs = dbRetryDelayMs;
    }

    /**
     * Verarbeitet ein komplettes Nachrichtenpaket aus chat.persist.
     * Das direkte Parsen des JSON-Bodys per ObjectMapper sorgt dafuer, dass auch Nachrichten
     * ohne Spring-Header (__TypeId__) — nur mit content_type: application/json — sauber funktionieren.
     */
    @RabbitListener(
            queues = RabbitConfiguration.PERSIST_QUEUE_NAME,
            containerFactory = "batchListenerContainerFactory")
    public void onBatch(List<Message> rawMessages, Channel channel) throws IOException {
        if (rawMessages == null || rawMessages.isEmpty()) {
            return;
        }

        List<ParsedEntry> validEntries = new ArrayList<>();
        for (Message rawMessage : rawMessages) {
            long deliveryTag = rawMessage.getMessageProperties().getDeliveryTag();
            ChatMessage parsed = parseAndValidate(rawMessage.getBody());
            if (parsed == null) {
                // Ungueltige Nachricht ohne Requeue ablehnen -> landet direkt in chat.dlq.
                log.warn("Ungueltige Nachricht (Tag {}) wird an {} abgewiesen",
                        deliveryTag, RabbitConfiguration.DLQ_NAME);
                channel.basicNack(deliveryTag, false, false);
            } else {
                validEntries.add(new ParsedEntry(deliveryTag, parsed));
            }
        }

        if (validEntries.isEmpty()) {
            return;
        }

        persistValidEntries(validEntries, channel);
    }

    /**
     * Schreibt alle gueltigen Nachrichten des Pakets in PostgreSQL und fuehrt bei Erfolg
     * fuer jede Nachricht das manuelle ACK aus. Unterscheidet zwischen dauerhaften Datenfehlern
     * (Einzel-Fallback) und voruebergehenden Verbindungsfehlern (Retry mit Backoff).
     */
    private void persistValidEntries(List<ParsedEntry> validEntries, Channel channel) throws IOException {
        List<ChatMessage> batch = extractMessages(validEntries);

        for (int attempt = 1; attempt <= dbRetryAttempts; attempt++) {
            try {
                repository.saveBatch(batch);
                ackAll(validEntries, channel);
                log.debug("Paket mit {} Nachrichten gespeichert und bestaetigt", validEntries.size());
                return;
            } catch (DataIntegrityViolationException ex) {
                // Einzelne defekte Zeile im Paket: Zeile fuer Zeile speichern, damit gute Zeilen bleiben.
                log.warn("Datenintegritaetsfehler im Paket ({} Zeilen), wechsle auf Einzelverarbeitung: {}",
                        validEntries.size(), ex.getMessage());
                persistOneByOne(validEntries, channel);
                return;
            } catch (DataAccessException | TransactionException ex) {
                // Voruebergehender Datenbankausfall (z. B. Postgres gestoppt in S7):
                // DataAccessException kommt bei SQL-Fehlern, TransactionException schon beim Oeffnen der Verbindung.
                log.warn("Datenbank nicht erreichbar (Versuch {}/{} fuer {} Nachrichten): {}",
                        attempt, dbRetryAttempts, validEntries.size(), ex.getMessage());
                boolean keepWaiting = sleepBeforeRetry(attempt);
                if (!keepWaiting) {
                    nackRequeueAll(validEntries, channel);
                    return;
                }
            }
        }

        // Alle Wiederholungen ausgeschoepft: Nachrichten mit requeue=true zurueck in die Queue geben.
        log.error("Datenbank blieb nach {} Versuchen unerreichbar, lege {} Nachrichten zurueck in {}",
                dbRetryAttempts, validEntries.size(), RabbitConfiguration.PERSIST_QUEUE_NAME);
        nackRequeueAll(validEntries, channel);
    }

    /**
     * Schreibt ein fehlgeschlagenes Paket einmalig Zeile fuer Zeile.
     * Gueltige Zeilen werden gespeichert und per ACK bestaetigt, nur wirklich defekte Zeilen gehen in chat.dlq.
     */
    private void persistOneByOne(List<ParsedEntry> entries, Channel channel) throws IOException {
        for (ParsedEntry entry : entries) {
            try {
                repository.saveSingle(entry.message());
                channel.basicAck(entry.deliveryTag(), false);
            } catch (DataIntegrityViolationException ex) {
                log.warn("Nachricht {} wegen Datenfehler in {} verschoben: {}",
                        entry.message().id(), RabbitConfiguration.DLQ_NAME, ex.getMessage());
                channel.basicNack(entry.deliveryTag(), false, false);
            } catch (DataAccessException | TransactionException ex) {
                log.warn("Datenbankfehler waehrend Einzelverarbeitung fuer {}, lege Nachricht zurueck: {}",
                        entry.message().id(), ex.getMessage());
                channel.basicNack(entry.deliveryTag(), false, true);
            }
        }
    }

    /**
     * Deserialisiert den JSON-Inhalt einer AMQP-Nachricht und prueft alle Pflichtfelder.
     * Gibt null zurueck, wenn JSON ungueltig ist oder ein Pflichtfeld fehlt.
     */
    private ChatMessage parseAndValidate(byte[] body) {
        try {
            ChatMessage parsed = objectMapper.readValue(body, ChatMessage.class);
            if (parsed.id() == null) {
                return null;
            }
            if (parsed.roomId() == null || parsed.roomId().isBlank()) {
                return null;
            }
            if (parsed.sender() == null || parsed.sender().isBlank()) {
                return null;
            }
            if (parsed.text() == null || parsed.text().isBlank()) {
                return null;
            }
            if (parsed.sentAt() == null) {
                return null;
            }
            return parsed;
        } catch (IOException ex) {
            log.warn("JSON konnte nicht geparst werden: {}", ex.getMessage());
            return null;
        }
    }

    /**
     * Extrahiert die reinen ChatMessage-Objekte aus den geparsten Paket-Eintraegen.
     */
    private List<ChatMessage> extractMessages(List<ParsedEntry> entries) {
        List<ChatMessage> messages = new ArrayList<>(entries.size());
        for (ParsedEntry entry : entries) {
            messages.add(entry.message());
        }
        return messages;
    }

    /**
     * Bestaetigt alle erfolgreich in PostgreSQL gespeicherten Nachrichten einzeln bei RabbitMQ.
     */
    private void ackAll(List<ParsedEntry> entries, Channel channel) throws IOException {
        for (ParsedEntry entry : entries) {
            channel.basicAck(entry.deliveryTag(), false);
        }
    }

    /**
     * Gibt alle Nachrichten des Pakets bei anhaltendem Datenbankausfall an die Queue zurueck.
     */
    private void nackRequeueAll(List<ParsedEntry> entries, Channel channel) throws IOException {
        for (ParsedEntry entry : entries) {
            channel.basicNack(entry.deliveryTag(), false, true);
        }
    }

    /**
     * Wartet zwischen zwei Datenbank-Wiederholungen und bricht sauber ab, falls der Dienst gestoppt wird.
     */
    private boolean sleepBeforeRetry(int attempt) {
        if (attempt >= dbRetryAttempts) {
            return false;
        }
        try {
            Thread.sleep(dbRetryDelayMs);
            return true;
        } catch (InterruptedException ex) {
            // Interrupt-Flag wiederherstellen, damit Spring den Container sauber herunterfahren kann.
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Verbindet das RabbitMQ-Delivery-Tag mit der zugehoerigen geparsten Chat-Nachricht.
     */
    private record ParsedEntry(long deliveryTag, ChatMessage message) {
    }
}
