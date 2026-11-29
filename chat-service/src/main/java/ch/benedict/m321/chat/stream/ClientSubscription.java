package ch.benedict.m321.chat.stream;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import ch.benedict.m321.chat.message.Message;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Repraesentiert eine einzelne offene SSE-Verbindung eines Clients zu einem Raum.
 * Synchronisiert das Nachladen (Last-Event-ID) mit parallel eintreffenden Live-Nachrichten,
 * sodass beim Uebergang weder Nachrichten verloren gehen noch doppelt gesendet werden.
 */
public class ClientSubscription {

    private static final Logger log = LoggerFactory.getLogger(ClientSubscription.class);

    /** Maximale Anzahl gemerkter IDs pro Client zur Duplikatvermeidung ohne Speicherleck. */
    private static final int MAX_TRACKED_IDS = 5000;

    private final String roomId;
    private final SseEmitter emitter;
    private final List<PendingEvent> pendingLiveEvents = new ArrayList<>();
    private final Deque<UUID> deliveredOrder = new ArrayDeque<>();
    private final Set<UUID> deliveredIds = new HashSet<>();

    /** Solange true, werden eintreffende Live-Nachrichten zwischengespeichert statt sofort gesendet. */
    private boolean replaying;

    /** Markiert, ob die Verbindung bereits beendet oder fehlgeschlagen ist. */
    private boolean closed;

    /**
     * Legt ein neues Client-Abo fuer einen Raum an.
     * Bei startInReplayMode=true werden Live-Ereignisse gepuffert, bis das Nachladen abgeschlossen ist.
     */
    public ClientSubscription(String roomId, SseEmitter emitter, boolean startInReplayMode) {
        this.roomId = roomId;
        this.emitter = emitter;
        this.replaying = startInReplayMode;
        this.closed = false;
    }

    /**
     * Liefert die Kennung des Raums, fuer den dieser Client angemeldet ist.
     */
    public String getRoomId() {
        return roomId;
    }

    /**
     * Liefert den zugrunde liegenden Spring-SseEmitter fuer die Rueckgabe im Controller.
     */
    public SseEmitter getEmitter() {
        return emitter;
    }

    /**
     * Sendet einen ersten SSE-Kommentar, damit der HTTP-Header Content-Type: text/event-stream
     * sofort an den Client geschickt wird und nicht erst auf die erste Chat-Nachricht wartet.
     */
    public synchronized boolean sendInitialComment() {
        if (closed) {
            return false;
        }
        try {
            SseEmitter.SseEventBuilder event = SseEmitter.event().comment("connected");
            emitter.send(event);
            return true;
        } catch (IOException | IllegalStateException ex) {
            closed = true;
            log.debug("Initialer SSE-Kommentar fuer Raum {} fehlgeschlagen: {}", roomId, ex.getMessage());
            return false;
        }
    }

    /**
     * Stellt eine Live-Nachricht zu oder puffert sie waehrend einer laufenden Nachlade-Phase.
     * Gibt false zurueck, wenn die Verbindung tot ist und entfernt werden muss.
     */
    public synchronized boolean deliverLive(Message message, String jsonPayload) {
        if (closed) {
            return false;
        }
        if (replaying) {
            pendingLiveEvents.add(new PendingEvent(message.id(), jsonPayload));
            return true;
        }
        return sendIfNotDelivered(message.id(), jsonPayload);
    }

    /**
     * Schliesst die Nachlade-Phase ab: sendet zuerst alle fehlenden Nachrichten in Reihenfolge,
     * danach alle waehrenddessen gepufferten Live-Nachrichten ohne Duplikate, und schaltet auf Live um.
     */
    public synchronized boolean finishReplayAndFlush(List<Message> missedMessages,
                                                     UUID anchorId,
                                                     ObjectMapper objectMapper) {
        if (closed) {
            return false;
        }

        // Die bereits bekannte Anker-Nachricht darf niemals erneut gesendet werden.
        if (anchorId != null) {
            rememberDeliveredId(anchorId);
        }

        for (Message missed : missedMessages) {
            String json = serializeMessage(missed, objectMapper);
            if (json == null) {
                continue;
            }
            boolean sent = sendIfNotDelivered(missed.id(), json);
            if (!sent) {
                return false;
            }
        }

        for (PendingEvent pending : pendingLiveEvents) {
            boolean sent = sendIfNotDelivered(pending.messageId(), pending.jsonPayload());
            if (!sent) {
                return false;
            }
        }
        pendingLiveEvents.clear();
        replaying = false;
        return true;
    }

    /**
     * Beendet die SSE-Verbindung sauber, zum Beispiel beim Herunterfahren der Instanz.
     */
    public synchronized void closeQuietly() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            emitter.complete();
        } catch (IllegalStateException ex) {
            log.debug("SSE-Emitter fuer Raum {} war bereits geschlossen", roomId);
        }
    }

    /**
     * Sendet genau ein SSE-Ereignis mit id- und data-Feld, sofern diese ID noch nicht gesendet wurde.
     */
    private boolean sendIfNotDelivered(UUID messageId, String jsonPayload) {
        if (deliveredIds.contains(messageId)) {
            return true;
        }
        try {
            SseEmitter.SseEventBuilder event = SseEmitter.event()
                    .id(messageId.toString())
                    .data(jsonPayload);
            emitter.send(event);
            rememberDeliveredId(messageId);
            return true;
        } catch (IOException | IllegalStateException ex) {
            closed = true;
            log.debug("SSE-Client in Raum {} getrennt: {}", roomId, ex.getMessage());
            return false;
        }
    }

    /**
     * Merkt sich eine zugestellte Nachrichten-ID in begrenzter Groesse gegen Duplikate.
     */
    private void rememberDeliveredId(UUID messageId) {
        if (deliveredIds.contains(messageId)) {
            return;
        }
        if (deliveredOrder.size() >= MAX_TRACKED_IDS) {
            UUID oldest = deliveredOrder.pollFirst();
            if (oldest != null) {
                deliveredIds.remove(oldest);
            }
        }
        deliveredOrder.addLast(messageId);
        deliveredIds.add(messageId);
    }

    /**
     * Wandelt eine Nachricht mit dem gemeinsamen ObjectMapper in JSON um.
     * Dadurch hat das data-Feld exakt dasselbe Format wie in chat.persist.
     */
    private String serializeMessage(Message message, ObjectMapper objectMapper) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException ex) {
            log.warn("Nachricht {} konnte fuer SSE nicht als JSON serialisiert werden: {}",
                    message.id(), ex.getMessage());
            return null;
        }
    }

    /**
     * Hilfsdatensatz fuer eine waehrend der Nachlade-Phase gepufferte Live-Nachricht.
     */
    private record PendingEvent(UUID messageId, String jsonPayload) {
    }
}
