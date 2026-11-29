package ch.benedict.m321.chat.message;

import java.time.Instant;
import java.util.UUID;

/**
 * Unveraenderlicher Datensatz einer Chat-Nachricht. Dasselbe JSON-Format wird ueber
 * REST zurueckgegeben, in die RabbitMQ-Queues gelegt und per SSE als data-Feld ausgeliefert.
 */
public record Message(
        UUID id,
        String roomId,
        String sender,
        String text,
        Instant sentAt) {
}
