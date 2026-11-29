package ch.benedict.m321.chat.stream;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import ch.benedict.m321.chat.message.Message;
import ch.benedict.m321.chat.message.MessageRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Verwaltet alle offenen SSE-Verbindungen dieser chat-service-Instanz, gruppiert nach Raum.
 * Sorgt beim Neuverbinden mit Last-Event-ID fuer lueckenloses Nachladen aus PostgreSQL und
 * Ringpuffer und verteilt eingehende RabbitMQ-Nachrichten nur an Clients des jeweiligen Raums.
 */
@Service
public class StreamBroker {

    private static final Logger log = LoggerFactory.getLogger(StreamBroker.class);

    private final MessageRepository messageRepository;
    private final RecentMessageBuffer recentMessageBuffer;
    private final ObjectMapper objectMapper;

    /** Aktive SSE-Verbindungen pro roomId; CopyOnWriteArrayList erlaubt sicheres Iterieren. */
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<ClientSubscription>> subscriptionsByRoom =
            new ConcurrentHashMap<>();

    /**
     * Verbindet den StreamBroker mit Datenbank, Ringpuffer und JSON-Serialisierer.
     */
    public StreamBroker(MessageRepository messageRepository,
                        RecentMessageBuffer recentMessageBuffer,
                        ObjectMapper objectMapper) {
        this.messageRepository = messageRepository;
        this.recentMessageBuffer = recentMessageBuffer;
        this.objectMapper = objectMapper;
    }

    /**
     * Oeffnet eine neue SSE-Verbindung fuer den gewuenschten Raum.
     * Ist eine Last-Event-ID gesetzt, werden zuerst alle fehlenden Nachrichten nachgeliefert,
     * bevor die Verbindung nahtlos in den Live-Betrieb uebergeht.
     */
    public SseEmitter subscribe(String roomId, UUID lastEventId) {
        // Timeout 0 bedeutet: kein vorzeitiges serverseitiges Trennen des Event-Streams.
        SseEmitter emitter = new SseEmitter(0L);
        boolean needsReplay = (lastEventId != null);
        ClientSubscription subscription = new ClientSubscription(roomId, emitter, needsReplay);

        CopyOnWriteArrayList<ClientSubscription> roomList = subscriptionsByRoom.computeIfAbsent(
                roomId, key -> new CopyOnWriteArrayList<>());

        // Zuerst registrieren, danach nachladen: so geht waehrend des Nachladens keine Live-Nachricht verloren.
        roomList.add(subscription);
        registerCleanupCallbacks(subscription);

        boolean connected = subscription.sendInitialComment();
        if (!connected) {
            removeSubscription(subscription);
            return emitter;
        }

        if (needsReplay) {
            List<Message> missedMessages = collectMissedMessages(roomId, lastEventId);
            boolean flushed = subscription.finishReplayAndFlush(missedMessages, lastEventId, objectMapper);
            if (!flushed) {
                removeSubscription(subscription);
            }
        }

        log.debug("SSE-Client fuer Raum {} verbunden (Last-Event-ID: {})", roomId, lastEventId);
        return emitter;
    }

    /**
     * Verteilt eine vom RabbitMQ-Listener empfangene Nachricht an alle Clients ihres Raums.
     * Clients in anderen Raeumen erhalten diese Nachricht nicht.
     */
    public void publishToRoom(Message message) {
        CopyOnWriteArrayList<ClientSubscription> roomList = subscriptionsByRoom.get(message.roomId());
        if (roomList == null || roomList.isEmpty()) {
            return;
        }

        String jsonPayload = serializeMessage(message);
        if (jsonPayload == null) {
            return;
        }

        for (ClientSubscription subscription : roomList) {
            boolean delivered = subscription.deliverLive(message, jsonPayload);
            if (!delivered) {
                removeSubscription(subscription);
            }
        }
    }

    /**
     * Schliesst alle offenen SSE-Verbindungen beim Beenden der Instanz, damit Spring Boot
     * beim Herunterskalieren (--scale chat-service=1) schnell herunterfaehrt und die Live-Queue verschwindet.
     */
    @PreDestroy
    public void shutdown() {
        for (CopyOnWriteArrayList<ClientSubscription> roomList : subscriptionsByRoom.values()) {
            for (ClientSubscription subscription : roomList) {
                subscription.closeQuietly();
            }
            roomList.clear();
        }
        subscriptionsByRoom.clear();
    }

    /**
     * Sammelt fehlende Nachrichten nach lastEventId aus PostgreSQL und dem Ringpuffer.
     * Beide Quellen werden per ID zusammengefuehrt, dedupliziert und chronologisch sortiert.
     */
    private List<Message> collectMissedMessages(String roomId, UUID lastEventId) {
        Map<UUID, Message> mergedById = new LinkedHashMap<>();
        Message anchor = null;

        // 1. Quelle: PostgreSQL (enthaelt den dauerhaften Verlauf ueber alle Instanzen hinweg).
        try {
            anchor = messageRepository.findById(lastEventId);
            if (anchor != null) {
                List<Message> fromDatabase = messageRepository.findAfter(
                        roomId, anchor.sentAt(), anchor.id());
                for (Message message : fromDatabase) {
                    mergedById.put(message.id(), message);
                }
            }
        } catch (DataAccessException ex) {
            // Bei einem Datenbankausfall faellt das Nachladen sauber auf den Ringpuffer zurueck.
            log.warn("Datenbank fuer Last-Event-ID {} nicht erreichbar, nutze Ringpuffer: {}",
                    lastEventId, ex.getMessage());
        }

        // 2. Quelle: In-Memory-Ringpuffer (schliesst die 200-ms-Luecke vor dem naechsten Batch-Write).
        List<Message> fromBufferById = recentMessageBuffer.findAfterId(roomId, lastEventId);
        if (fromBufferById != null) {
            for (Message message : fromBufferById) {
                mergedById.put(message.id(), message);
            }
        } else if (anchor != null) {
            List<Message> fromBufferByTime = recentMessageBuffer.findAfterTimestamp(
                    roomId, anchor.sentAt(), anchor.id());
            for (Message message : fromBufferByTime) {
                mergedById.put(message.id(), message);
            }
        }

        // Die Anker-Nachricht selbst entfernen und nur Nachrichten des gewuenschten Raums behalten.
        mergedById.remove(lastEventId);
        List<Message> result = new ArrayList<>();
        for (Message candidate : mergedById.values()) {
            if (roomId.equals(candidate.roomId())) {
                result.add(candidate);
            }
        }

        result.sort(new MessageChronologicalComparator());
        log.debug("{} fehlende Nachrichten fuer Raum {} nach {} gesammelt",
                result.size(), roomId, lastEventId);
        return result;
    }

    /**
     * Haengt Aufraeum-Callbacks an den SseEmitter, damit getrennte Clients sofort aus der Liste verschwinden.
     */
    private void registerCleanupCallbacks(ClientSubscription subscription) {
        SseEmitter emitter = subscription.getEmitter();
        emitter.onCompletion(() -> removeSubscription(subscription));
        emitter.onTimeout(() -> removeSubscription(subscription));
        emitter.onError(ex -> removeSubscription(subscription));
    }

    /**
     * Entfernt eine beendete Verbindung aus der Raumliste und raeumt leere Listen auf.
     */
    private void removeSubscription(ClientSubscription subscription) {
        String roomId = subscription.getRoomId();
        CopyOnWriteArrayList<ClientSubscription> roomList = subscriptionsByRoom.get(roomId);
        if (roomList != null) {
            roomList.remove(subscription);
        }
    }

    /**
     * Serialisiert eine Nachricht genau einmal als JSON fuer alle Empfaenger im Raum.
     */
    private String serializeMessage(Message message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException ex) {
            log.warn("Nachricht {} konnte nicht serialisiert werden: {}", message.id(), ex.getMessage());
            return null;
        }
    }

    /**
     * Sortiert Nachrichten aufsteigend nach Sendezeitpunkt und bei Gleichheit nach UUID.
     * Als eigene benannte Klasse umgesetzt statt als verschachtelter Lambda-Ausdruck.
     */
    private static class MessageChronologicalComparator implements Comparator<Message> {

        /**
         * Vergleicht zwei Nachrichten anhand ihres Sendezeitpunkts und der ID.
         */
        @Override
        public int compare(Message first, Message second) {
            int timeComparison = first.sentAt().compareTo(second.sentAt());
            if (timeComparison != 0) {
                return timeComparison;
            }
            return first.id().compareTo(second.id());
        }
    }
}
