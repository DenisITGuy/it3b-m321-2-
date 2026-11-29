package ch.benedict.m321.chat.message;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import ch.benedict.m321.chat.rabbit.RabbitConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

/**
 * Fachlogik fuer Chat-Nachrichten. Diese Klasse trennt die REST-Schicht von RabbitMQ
 * und PostgreSQL und stellt sicher, dass jede Nachricht beim Senden eine eigene UUID
 * und einen streng monotonen Mikrosekunden-Zeitstempel erhaelt.
 */
@Service
public class MessageService {

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);

    private final RabbitTemplate rabbitTemplate;
    private final MessageRepository messageRepository;

    /** Letzter vergebener Zeitstempel dieser Instanz, geschuetzt durch synchronized. */
    private Instant lastSentAt = Instant.EPOCH;

    /**
     * Verbindet den Service mit RabbitMQ zum Publizieren und dem Repository zum Lesen.
     * Es findet hier kein Schreibzugriff auf die Datenbank statt.
     */
    public MessageService(RabbitTemplate rabbitTemplate, MessageRepository messageRepository) {
        this.rabbitTemplate = rabbitTemplate;
        this.messageRepository = messageRepository;
    }

    /**
     * Liest den gespeicherten Verlauf eines Raums aus der Datenbank.
     * Reiner Lesezugriff, der keine Nachricht veraendert.
     */
    public List<Message> loadHistory(String roomId, int limit) {
        log.debug("Verlauf angefordert: Raum {}, hoechstens {} Nachrichten", roomId, limit);
        return messageRepository.findLatest(roomId, limit);
    }

    /**
     * Erzeugt eine vollstaendige Nachricht mit UUID und Sendezeitpunkt und publiziert sie
     * auf den Fanout-Exchange chat.messages. Der Aufruf beruehrt PostgreSQL bewusst nicht,
     * damit die Live-Zustellung auch bei gestoppter Datenbank weiterlaeuft.
     */
    public Message sendMessage(NewMessage incoming) {
        UUID id = UUID.randomUUID();
        Instant sentAt = nextMonotonicSentAt();

        Message message = new Message(
                id,
                incoming.roomId(),
                incoming.sender(),
                incoming.text(),
                sentAt);

        // Ein Fanout-Exchange ignoriert den Routing-Key, deshalb bleibt er leer.
        rabbitTemplate.convertAndSend(RabbitConfiguration.EXCHANGE_NAME, "", message);
        log.debug("Nachricht {} von {} fuer Raum {} auf Exchange {} publiziert",
                id, incoming.sender(), incoming.roomId(), RabbitConfiguration.EXCHANGE_NAME);
        return message;
    }

    /**
     * Liefert einen streng steigenden Zeitstempel in Mikrosekunden-Aufloesung.
     * PostgreSQL speichert TIMESTAMPTZ auf Mikrosekunden genau; durch streng steigende Werte
     * bleibt die Reihenfolge beim Nachladen per Last-Event-ID auch unter hoher Last eindeutig.
     */
    private synchronized Instant nextMonotonicSentAt() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (!now.isAfter(lastSentAt)) {
            now = lastSentAt.plus(1, ChronoUnit.MICROS);
        }
        lastSentAt = now;
        return now;
    }
}
