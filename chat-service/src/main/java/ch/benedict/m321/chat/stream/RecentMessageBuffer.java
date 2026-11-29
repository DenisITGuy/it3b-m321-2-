package ch.benedict.m321.chat.stream;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import ch.benedict.m321.chat.message.Message;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Begrenzter Ringpuffer im Arbeitsspeicher fuer die juengsten Nachrichten pro Raum.
 * Ergaenzt die PostgreSQL-Abfrage beim Nachladen ueber Last-Event-ID, damit auch Nachrichten
 * nicht fehlen, die der batch-writer gerade noch sammelt (bis zu 200 ms Verzoegerung).
 */
@Component
public class RecentMessageBuffer {

    private final int maxPerRoom;
    private final ConcurrentHashMap<String, RoomRingBuffer> buffersByRoom = new ConcurrentHashMap<>();

    /**
     * Erstellt den Puffer mit einer festen Obergrenze pro Raum.
     * Die Obergrenze verhindert, dass der Arbeitsspeicher der Instanz unbegrenzt waechst.
     */
    public RecentMessageBuffer(@Value("${app.live.recent-buffer-size:1000}") int maxPerRoom) {
        this.maxPerRoom = maxPerRoom;
    }

    /**
     * Nimmt eine ueber RabbitMQ empfangene Nachricht in den Ringpuffer ihres Raums auf.
     * Ist der Puffer voll, wird die aelteste Nachricht verdraengt.
     */
    public void record(Message message) {
        RoomRingBuffer ringBuffer = buffersByRoom.computeIfAbsent(
                message.roomId(), key -> new RoomRingBuffer(maxPerRoom));
        ringBuffer.add(message);
    }

    /**
     * Liefert alle gepufferten Nachrichten eines Raums, die nach der angegebenen ID eintrafen.
     * Gibt null zurueck, wenn die Referenz-ID nicht mehr im Ringpuffer liegt.
     */
    public List<Message> findAfterId(String roomId, UUID anchorId) {
        RoomRingBuffer ringBuffer = buffersByRoom.get(roomId);
        if (ringBuffer == null) {
            return null;
        }
        return ringBuffer.findAfterId(anchorId);
    }

    /**
     * Liefert alle gepufferten Nachrichten eines Raums, deren Zeitstempel nach dem
     * Referenzpunkt liegt. Wird genutzt, wenn die Referenz-ID nur noch in PostgreSQL steht.
     */
    public List<Message> findAfterTimestamp(String roomId, Instant afterSentAt, UUID afterId) {
        RoomRingBuffer ringBuffer = buffersByRoom.get(roomId);
        if (ringBuffer == null) {
            return new ArrayList<>();
        }
        return ringBuffer.findAfterTimestamp(afterSentAt, afterId);
    }

    /**
     * Thread-sicherer Ringpuffer fuer genau einen Raum.
     * Alle Zugriffe sind synchronisiert, weil RabbitMQ-Listener und HTTP-Threads gleichzeitig zugreifen.
     */
    private static class RoomRingBuffer {

        private final int capacity;
        private final Deque<Message> messages = new ArrayDeque<>();
        private final Set<UUID> knownIds = new HashSet<>();

        /**
         * Legt einen leeren Ringpuffer mit der angegebenen Maximalkapazitaet an.
         */
        private RoomRingBuffer(int capacity) {
            this.capacity = capacity;
        }

        /**
         * Fuegt eine Nachricht an das Ende an, sofern ihre ID noch nicht enthalten ist.
         * Ueberschreitet die Groesse die Kapazitaet, wird das aelteste Element entfernt.
         */
        private synchronized void add(Message message) {
            if (knownIds.contains(message.id())) {
                return;
            }
            if (messages.size() >= capacity && capacity > 0) {
                Message oldest = messages.pollFirst();
                if (oldest != null) {
                    knownIds.remove(oldest.id());
                }
            }
            if (capacity > 0) {
                messages.addLast(message);
                knownIds.add(message.id());
            }
        }

        /**
         * Sammelt alle Nachrichten nach anchorId in der Reihenfolge ihres Eintreffens.
         * Gibt null zurueck, falls anchorId im Puffer nicht gefunden wurde.
         */
        private synchronized List<Message> findAfterId(UUID anchorId) {
            if (!knownIds.contains(anchorId)) {
                return null;
            }
            List<Message> result = new ArrayList<>();
            boolean foundAnchor = false;
            for (Message candidate : messages) {
                if (foundAnchor) {
                    result.add(candidate);
                } else if (candidate.id().equals(anchorId)) {
                    foundAnchor = true;
                }
            }
            return result;
        }

        /**
         * Sammelt alle gepufferten Nachrichten streng nach dem Referenz-Zeitstempel.
         * Dient als Ergaenzung zur Datenbankabfrage fuer die juengsten Millisekunden.
         */
        private synchronized List<Message> findAfterTimestamp(Instant afterSentAt, UUID afterId) {
            List<Message> result = new ArrayList<>();
            for (Message candidate : messages) {
                if (candidate.id().equals(afterId)) {
                    continue;
                }
                int timeCompare = candidate.sentAt().compareTo(afterSentAt);
                if (timeCompare > 0) {
                    result.add(candidate);
                } else if (timeCompare == 0 && candidate.id().compareTo(afterId) > 0) {
                    result.add(candidate);
                }
            }
            return result;
        }
    }
}
