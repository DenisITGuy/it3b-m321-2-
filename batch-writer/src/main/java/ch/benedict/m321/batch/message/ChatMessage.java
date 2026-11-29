package ch.benedict.m321.batch.message;

import java.time.Instant;
import java.util.UUID;

/**
 * Unveraenderlicher Datensatz fuer eine aus chat.persist gelesene Chat-Nachricht.
 * Die Feldnamen entsprechen exakt dem JSON-Vertrag des chat-service.
 */
public record ChatMessage(
        UUID id,
        String roomId,
        String sender,
        String text,
        Instant sentAt) {
}
