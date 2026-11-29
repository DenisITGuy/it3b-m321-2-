package ch.benedict.m321.chat.message;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Liest gespeicherte Nachrichten aus PostgreSQL fuer den Verlauf und fuer das Nachholen
 * nach einem Verbindungsabbruch (Last-Event-ID). Der chat-service schreibt selbst nicht
 * in diese Tabelle; einziger Schreiber ist der batch-writer.
 */
@Repository
public class MessageRepository {

    private static final Logger log = LoggerFactory.getLogger(MessageRepository.class);

    private final JdbcTemplate jdbcTemplate;

    /**
     * Erhaelt den JdbcTemplate per Konstruktor-Injektion von Spring.
     * Dadurch bleibt die Klasse einfach testbar.
     */
    public MessageRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Liest die letzten Nachrichten eines Raums, neueste zuerst.
     * Nutzt Prepared Statements, damit keine SQL-Injection moeglich ist.
     */
    public List<Message> findLatest(String roomId, int limit) {
        String sql = "SELECT id, room_id, sender, text, sent_at "
                   + "FROM message "
                   + "WHERE room_id = ? "
                   + "ORDER BY sent_at DESC, id DESC "
                   + "LIMIT ?";

        log.debug("Lese die letzten {} Nachrichten aus Raum {}", limit, roomId);
        List<Message> found = jdbcTemplate.query(sql, this::mapRow, roomId, limit);
        log.debug("{} Nachrichten aus Raum {} gelesen", found.size(), roomId);
        return found;
    }

    /**
     * Sucht eine einzelne Nachricht anhand ihrer UUID.
     * Wird beim Neuverbinden mit Last-Event-ID gebraucht, um den genauen Zeitstempel
     * der zuletzt erhaltenen Nachricht zu ermitteln.
     */
    public Message findById(UUID messageId) {
        String sql = "SELECT id, room_id, sender, text, sent_at "
                   + "FROM message "
                   + "WHERE id = ?";

        List<Message> found = jdbcTemplate.query(sql, this::mapRow, messageId);
        if (found.isEmpty()) {
            return null;
        }
        return found.get(0);
    }

    /**
     * Liest alle Nachrichten eines Raums, die nach dem gegebenen Referenzpunkt gesendet wurden.
     * Die Sortierung nach sent_at und id stellt sicher, dass die Reihenfolge stabil bleibt.
     */
    public List<Message> findAfter(String roomId, Instant afterSentAt, UUID afterId) {
        String sql = "SELECT id, room_id, sender, text, sent_at "
                   + "FROM message "
                   + "WHERE room_id = ? "
                   + "  AND (sent_at > ? OR (sent_at = ? AND id > ?)) "
                   + "ORDER BY sent_at ASC, id ASC";

        Timestamp afterTimestamp = Timestamp.from(afterSentAt);
        List<Message> found = jdbcTemplate.query(
                sql, this::mapRow, roomId, afterTimestamp, afterTimestamp, afterId);
        log.debug("{} fehlende Nachrichten fuer Raum {} nach {} gefunden",
                found.size(), roomId, afterId);
        return found;
    }

    /**
     * Uebertraegt eine einzelne Datenbankzeile in ein Message-Objekt.
     * JdbcTemplate ruft diese Methode fuer jede gefundene Zeile auf.
     */
    private Message mapRow(ResultSet row, int rowNumber) throws SQLException {
        UUID id = row.getObject("id", UUID.class);
        String roomId = row.getString("room_id");
        String sender = row.getString("sender");
        String text = row.getString("text");
        Timestamp timestamp = row.getTimestamp("sent_at");
        Instant sentAt = timestamp.toInstant();
        return new Message(id, roomId, sender, text, sentAt);
    }
}
