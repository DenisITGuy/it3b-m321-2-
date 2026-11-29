package ch.benedict.m321.batch.message;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Schreibt Chat-Nachrichten gebuendelt und idempotent in die PostgreSQL-Tabelle message.
 * Durch ON CONFLICT (id) DO NOTHING erzeugen wiederholte Zustellungen niemals Duplikate.
 */
@Repository
public class MessageBatchRepository {

    private static final Logger log = LoggerFactory.getLogger(MessageBatchRepository.class);

    private static final String INSERT_SQL =
            "INSERT INTO message (id, room_id, sender, text, sent_at) "
            + "VALUES (?, ?, ?, ?, ?) "
            + "ON CONFLICT (id) DO NOTHING";

    private final JdbcTemplate jdbcTemplate;

    /**
     * Erhaelt den JdbcTemplate per Konstruktor-Injektion von Spring.
     */
    public MessageBatchRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Schreibt ein ganzes Paket von Nachrichten in genau einer Datenbank-Transaktion.
     * Die Liste wird nach id sortiert, damit zwei parallele batch-writer-Instanzen bei
     * ueberlappenden IDs keinen Deadlock in PostgreSQL ausloesen koennen.
     */
    @Transactional
    public void saveBatch(List<ChatMessage> messages) {
        if (messages.isEmpty()) {
            return;
        }

        List<ChatMessage> sortedMessages = new ArrayList<>(messages);
        sortedMessages.sort(new MessageIdComparator());

        BatchPreparedStatementSetter setter = new MessageBatchSetter(sortedMessages);
        jdbcTemplate.batchUpdate(INSERT_SQL, setter);
        log.debug("Paket mit {} Nachrichten in einer Transaktion geschrieben", sortedMessages.size());
    }

    /**
     * Schreibt genau eine einzelne Nachricht in einer eigenen Transaktion.
     * Wird nur im Fehlerfall genutzt, um eine einzelne kaputte Nachricht aus einem Paket
     * zu isolieren, ohne die uebrigen gueltigen Nachrichten zu verlieren.
     */
    @Transactional
    public void saveSingle(ChatMessage message) {
        Timestamp sentTimestamp = Timestamp.from(message.sentAt());
        jdbcTemplate.update(
                INSERT_SQL,
                message.id(),
                message.roomId(),
                message.sender(),
                message.text(),
                sentTimestamp);
    }

    /**
     * Fuellt die Prepared-Statement-Parameter fuer jede Zeile im Batch-INSERT.
     * Als benannte Klasse geschrieben, damit jede Spaltenzuordnung klar lesbar bleibt.
     */
    private static class MessageBatchSetter implements BatchPreparedStatementSetter {

        private final List<ChatMessage> messages;

        /**
         * Merkt sich die Liste der zu schreibenden Nachrichten fuer dieses Paket.
         */
        private MessageBatchSetter(List<ChatMessage> messages) {
            this.messages = messages;
        }

        /**
         * Traegt alle fuenf Spalten der i-ten Nachricht in das PreparedStatement ein.
         */
        @Override
        public void setValues(PreparedStatement statement, int index) throws SQLException {
            ChatMessage message = messages.get(index);
            statement.setObject(1, message.id());
            statement.setString(2, message.roomId());
            statement.setString(3, message.sender());
            statement.setString(4, message.text());
            statement.setTimestamp(5, Timestamp.from(message.sentAt()));
        }

        /**
         * Gibt die Anzahl Zeilen in diesem Paket zurueck.
         */
        @Override
        public int getBatchSize() {
            return messages.size();
        }
    }

    /**
     * Sortiert Nachrichten aufsteigend nach ihrer UUID fuer deadlockfreie Parallelverarbeitung.
     */
    private static class MessageIdComparator implements Comparator<ChatMessage> {

        /**
         * Vergleicht zwei Nachrichten anhand ihrer Primaerschluessel-UUID.
         */
        @Override
        public int compare(ChatMessage first, ChatMessage second) {
            return first.id().compareTo(second.id());
        }
    }
}
