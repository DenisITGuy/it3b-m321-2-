package ch.benedict.m321.batch;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Properties;
import java.util.UUID;

import ch.benedict.m321.batch.rabbit.RabbitConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integrationstests fuer den batch-writer mit echter RabbitMQ-Queue und echter PostgreSQL-Datenbank.
 * Prueft das gebuendelte Schreiben, die Duplikat-Sicherheit (S5), die Erholung nach einem
 * Datenbankausfall (S7) sowie das Aussortieren ungueltiger Nachrichten in chat.dlq.
 */
@Testcontainers
@SpringBootTest
class BatchWriterIntegrationTest {

    @Container
    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer(
            DockerImageName.parse("rabbitmq:3-management-alpine"));

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine"))
            .withDatabaseName("chat")
            .withUsername("chat")
            .withPassword("chat");

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private RabbitAdmin rabbitAdmin;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * Registriert die dynamischen Verbindungsdaten der Testcontainer fuer Spring Boot.
     * Kurze DB-Timeouts und Retry-Pausen sorgen fuer zuegige Testlaeufe beim Ausfall-Test (S7).
     */
    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);

        registry.add("spring.datasource.url",
                () -> POSTGRES.getJdbcUrl() + "?reWriteBatchedInserts=true&connectTimeout=2&socketTimeout=2");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.hikari.connection-timeout", () -> "2000");
        registry.add("spring.datasource.hikari.validation-timeout", () -> "1500");

        registry.add("app.batch.size", () -> "100");
        registry.add("app.batch.prefetch-count", () -> "100");
        registry.add("app.batch.receive-timeout-ms", () -> "200");
        registry.add("app.batch.db-retry-attempts", () -> "20");
        registry.add("app.batch.db-retry-delay-ms", () -> "500");
    }

    /**
     * Stellt vor jedem Test sicher, dass die Tabelle message existiert und leer ist
     * und dass chat.dlq keine Reste aus vorherigen Tests enthaelt.
     */
    @BeforeEach
    void prepareCleanState() {
        jdbcTemplate.execute(
                "CREATE TABLE IF NOT EXISTS message ("
                + "id UUID PRIMARY KEY, "
                + "room_id VARCHAR(100) NOT NULL, "
                + "sender VARCHAR(100) NOT NULL, "
                + "text TEXT NOT NULL, "
                + "sent_at TIMESTAMPTZ NOT NULL)");
        jdbcTemplate.execute("TRUNCATE TABLE message");
        rabbitAdmin.purgeQueue(RabbitConfiguration.DLQ_NAME, false);
    }

    /**
     * Prueft, dass 200 Nachrichten gebuendelt in PostgreSQL landen und die Queue danach leer ist.
     */
    @Test
    void writesBatchOfMessagesToDatabase() throws Exception {
        String roomId = "room-batch-" + UUID.randomUUID();
        int count = 200;

        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            String json = buildJson(id, roomId, "alice", "Nachricht " + i, Instant.now());
            sendRawJsonToPersist(json);
        }

        boolean reached = waitForMessageCount(count, 15000);
        assertTrue(reached, "Alle 200 Nachrichten muessen in der Tabelle message stehen");
        assertEquals(0, getQueueMessageCount(RabbitConfiguration.DLQ_NAME),
                "In chat.dlq darf keine Nachricht liegen");
    }

    /**
     * Prueft Szenario S5: Dieselbe Nachricht wird zweimal direkt in chat.persist gelegt,
     * nur mit dem Header content_type: application/json (ohne __TypeId__).
     * Erwartet wird genau eine Zeile in der Tabelle message und nichts in chat.dlq.
     */
    @Test
    void deduplicatesIdenticalMessageWithoutSpringTypeHeader() throws Exception {
        UUID duplicateId = UUID.randomUUID();
        String json = buildJson(duplicateId, "room-s5", "bob", "Doppelte Nachricht",
                Instant.parse("2026-10-01T10:00:00Z"));

        sendRawJsonToPersist(json);
        sendRawJsonToPersist(json);

        boolean reached = waitForMessageCount(1, 10000);
        assertTrue(reached, "Die Nachricht muss genau einmal gespeichert sein");

        // Kurz warten, damit die zweite Zustellung garantiert verarbeitet wurde.
        Thread.sleep(600);

        Integer rowCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message WHERE id = ?", Integer.class, duplicateId);
        assertEquals(1, rowCount, "Genau eine Zeile fuer die doppelte ID erwartet");
        assertEquals(0, getQueueMessageCount(RabbitConfiguration.DLQ_NAME),
                "Duplikate duerfen nicht in chat.dlq landen");
    }

    /**
     * Prueft Szenario S7: PostgreSQL wird kurzzeitig angehalten, waehrend 30 Nachrichten
     * eintreffen. Nach dem Fortsetzen der Datenbank muessen alle 30 Nachrichten ohne
     * manuellen Neustart des batch-writer vollstaendig in der Tabelle message stehen.
     */
    @Test
    void recoversAfterTemporaryDatabaseOutageWithoutDataLoss() throws Exception {
        String containerId = POSTGRES.getContainerId();
        int messageCount = 30;

        // PostgreSQL-Container pausieren, um einen echten Datenbankausfall nachzustellen.
        POSTGRES.getDockerClient().pauseContainerCmd(containerId).exec();
        try {
            for (int i = 0; i < messageCount; i++) {
                String json = buildJson(UUID.randomUUID(), "room-s7", "carol",
                        "Ausfall-Nachricht " + i, Instant.now());
                sendRawJsonToPersist(json);
            }
            // Drei Sekunden Ausfallzeit, damit der batch-writer aktiv in den Retry-Pfad laeuft.
            Thread.sleep(3000);
        } finally {
            POSTGRES.getDockerClient().unpauseContainerCmd(containerId).exec();
        }

        boolean reached = waitForMessageCount(messageCount, 20000);
        assertTrue(reached, "Alle 30 Nachrichten muessen nach dem DB-Ausfall in PostgreSQL landen");
        assertEquals(0, getQueueMessageCount(RabbitConfiguration.DLQ_NAME),
                "Bei voruebergehendem DB-Ausfall darf nichts in chat.dlq verloren gehen");
    }

    /**
     * Prueft, dass eine unlesbare Giftnachricht in chat.dlq wandert, waehrend gueltige
     * Nachrichten aus demselben Paket normal gespeichert werden.
     */
    @Test
    void routesMalformedMessageToDeadLetterQueueWithoutBlockingValidOnes() throws Exception {
        sendRawJsonToPersist("{\"kaputt\": true}");
        String validJson = buildJson(UUID.randomUUID(), "room-dlq", "dave",
                "Gueltige Nachricht", Instant.now());
        sendRawJsonToPersist(validJson);

        boolean reached = waitForMessageCount(1, 10000);
        assertTrue(reached, "Die gueltige Nachricht muss trotz Giftnachricht gespeichert werden");

        boolean dlqReached = waitForDlqCount(1, 10000);
        assertTrue(dlqReached, "Die kaputte Nachricht muss in chat.dlq liegen");
    }

    /**
     * Sendet eine rohe JSON-Nachricht direkt in chat.persist mit ausschliesslich
     * content_type: application/json (ohne __TypeId__-Header).
     */
    private void sendRawJsonToPersist(String json) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message rawMessage = new Message(json.getBytes(StandardCharsets.UTF_8), properties);
        rabbitTemplate.send("", RabbitConfiguration.PERSIST_QUEUE_NAME, rawMessage);
    }

    /**
     * Erzeugt einen JSON-String im exakten Format des chat-service.
     */
    private String buildJson(UUID id, String roomId, String sender, String text, Instant sentAt) {
        return "{"
                + "\"id\":\"" + id + "\","
                + "\"roomId\":\"" + roomId + "\","
                + "\"sender\":\"" + sender + "\","
                + "\"text\":\"" + text + "\","
                + "\"sentAt\":\"" + sentAt + "\""
                + "}";
    }

    /**
     * Wartet bis zum Zeitlimit darauf, dass mindestens expectedCount Zeilen in message stehen.
     */
    private boolean waitForMessageCount(int expectedCount, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                Integer current = jdbcTemplate.queryForObject("SELECT count(*) FROM message", Integer.class);
                if (current != null && current >= expectedCount) {
                    return true;
                }
            } catch (Exception ignored) {
                // Waehrend der DB-Erholung kurz weiter warten.
            }
            Thread.sleep(200);
        }
        return false;
    }

    /**
     * Wartet bis zum Zeitlimit darauf, dass mindestens expectedCount Nachrichten in chat.dlq liegen.
     */
    private boolean waitForDlqCount(int expectedCount, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (getQueueMessageCount(RabbitConfiguration.DLQ_NAME) >= expectedCount) {
                return true;
            }
            Thread.sleep(200);
        }
        return false;
    }

    /**
     * Liest die aktuelle Nachrichtenanzahl einer RabbitMQ-Queue ueber RabbitAdmin aus.
     */
    private int getQueueMessageCount(String queueName) {
        Properties props = rabbitAdmin.getQueueProperties(queueName);
        if (props == null) {
            return 0;
        }
        Object count = props.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
        if (count instanceof Integer intValue) {
            return intValue;
        }
        return 0;
    }
}
