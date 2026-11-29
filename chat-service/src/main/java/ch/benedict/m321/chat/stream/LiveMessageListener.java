package ch.benedict.m321.chat.stream;

import java.io.IOException;

import ch.benedict.m321.chat.message.Message;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Hoert auf die instanzeigene Live-Queue am Fanout-Exchange chat.messages.
 * Jede eintreffende Nachricht wird im Ringpuffer abgelegt und sofort an alle offenen
 * SSE-Verbindungen des betreffenden Raums weitergeleitet.
 */
@Component
public class LiveMessageListener {

    private static final Logger log = LoggerFactory.getLogger(LiveMessageListener.class);

    private final ObjectMapper objectMapper;
    private final RecentMessageBuffer recentMessageBuffer;
    private final StreamBroker streamBroker;

    /**
     * Verbindet den RabbitMQ-Listener mit JSON-Parser, Ringpuffer und SSE-Verteiler.
     */
    public LiveMessageListener(ObjectMapper objectMapper,
                               RecentMessageBuffer recentMessageBuffer,
                               StreamBroker streamBroker) {
        this.objectMapper = objectMapper;
        this.recentMessageBuffer = recentMessageBuffer;
        this.streamBroker = streamBroker;
    }

    /**
     * Empfaengt eine rohe AMQP-Nachricht aus der Live-Queue dieser Instanz.
     * Das direkte Auslesen des JSON-Bodys ueber ObjectMapper macht den Listener unabhaengig
     * von Spring-spezifischen Typ-Headern (__TypeId__).
     */
    @RabbitListener(queues = "#{liveQueueName}", containerFactory = "liveListenerContainerFactory")
    public void onLiveMessage(org.springframework.amqp.core.Message rawMessage) {
        byte[] body = rawMessage.getBody();
        Message chatMessage = parseMessage(body);
        if (chatMessage == null) {
            return;
        }

        // Zuerst im Ringpuffer sichern, dann an alle Clients im Raum ausliefern.
        recentMessageBuffer.record(chatMessage);
        streamBroker.publishToRoom(chatMessage);
    }

    /**
     * Deserialisiert den JSON-Byte-Inhalt in ein Message-Objekt.
     * Ungueltige Nachrichten werden protokolliert und verworfen, damit der Live-Betrieb weiterlaeuft.
     */
    private Message parseMessage(byte[] body) {
        try {
            Message parsed = objectMapper.readValue(body, Message.class);
            if (parsed.id() == null || parsed.roomId() == null || parsed.sentAt() == null) {
                log.warn("Unvollstaendige Live-Nachricht ohne Pflichtfelder verworfen");
                return null;
            }
            return parsed;
        } catch (IOException ex) {
            log.warn("Ungueltiges JSON in Live-Queue verworfen: {}", ex.getMessage());
            return null;
        }
    }
}
