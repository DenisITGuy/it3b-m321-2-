package ch.benedict.m321.chat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import ch.benedict.m321.chat.message.Message;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rabbitmq.client.ConnectionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integrationstest fuer die Live-Zustellung mit echtem RabbitMQ und echtem PostgreSQL.
 * Startet zwei vollstaendige chat-service-Instanzen auf getrennten Ports und prueft
 * die Verteilung ueber zwei Instanzen (S3) sowie das Nachladen per Last-Event-ID (S7).
 */
@Testcontainers
class LiveDeliveryIntegrationTest {

    @Container
    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer(
            DockerImageName.parse("rabbitmq:3-management-alpine"));

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine"))
            .withDatabaseName("chat")
            .withUsername("chat")
            .withPassword("chat");

    private static ServletWebServerApplicationContext instanceA;
    private static ServletWebServerApplicationContext instanceB;
    private static int portA;
    private static int portB;
    private static ObjectMapper objectMapper;
    private static HttpClient httpClient;

    /**
     * Faehrt zwei getrennte chat-service-Instanzen gegen denselben RabbitMQ-Broker
     * und dieselbe PostgreSQL-Datenbank hoch und legt die Tabelle message an.
     */
    @BeforeAll
    static void startTwoInstances() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        instanceA = startInstance();
        instanceB = startInstance();
        portA = instanceA.getWebServer().getPort();
        portB = instanceB.getWebServer().getPort();

        JdbcTemplate jdbcTemplate = instanceA.getBean(JdbcTemplate.class);
        jdbcTemplate.execute(
                "CREATE TABLE IF NOT EXISTS message ("
                + "id UUID PRIMARY KEY, "
                + "room_id VARCHAR(100) NOT NULL, "
                + "sender VARCHAR(100) NOT NULL, "
                + "text TEXT NOT NULL, "
                + "sent_at TIMESTAMPTZ NOT NULL)");
    }

    /**
     * Beendet beide Spring-Boot-Instanzen sauber nach dem Testlauf.
     */
    @AfterAll
    static void stopInstances() {
        if (instanceA != null) {
            instanceA.close();
        }
        if (instanceB != null) {
            instanceB.close();
        }
    }

    /**
     * Prueft, dass ein Verbindungsversuch zu RabbitMQ nach 3 s aufgibt statt nach 60 s.
     * Sonst bleibt der Senden-Knopf der Oberflaeche so lange gesperrt, wenn der Broker weg ist.
     */
    @Test
    void givesUpConnectingToRabbitAfterThreeSeconds() {
        CachingConnectionFactory connectionFactory = instanceA.getBean(CachingConnectionFactory.class);
        ConnectionFactory rabbitClient = connectionFactory.getRabbitConnectionFactory();

        assertEquals(3000, rabbitClient.getConnectionTimeout());
    }

    /**
     * Prueft Szenario S3: Zwei Instanzen mit je einem Client in Raum A und einem Client in Raum B.
     * Nachrichten an beide Instanzen muessen bei beiden Clients in Raum A genau einmal und
     * pro Absender in richtiger Reihenfolge ankommen; der Client in Raum B erhaelt nichts.
     */
    @Test
    void distributesMessagesAcrossTwoInstancesAndIsolatesRooms() throws Exception {
        String roomA = "room-a-" + UUID.randomUUID();
        String roomB = "room-b-" + UUID.randomUUID();

        SseTestClient clientA1 = openSseClient(portA, roomA, null);
        SseTestClient clientA2 = openSseClient(portB, roomA, null);
        SseTestClient clientB = openSseClient(portA, roomB, null);

        try {
            assertTrue(clientA1.awaitConnected(5), "Client A1 muss verbunden sein");
            assertTrue(clientA2.awaitConnected(5), "Client A2 muss verbunden sein");
            assertTrue(clientB.awaitConnected(5), "Client B muss verbunden sein");
            assertTrue(clientA1.getContentType().contains("text/event-stream"),
                    "Content-Type muss text/event-stream sein");

            int perInstance = 20;
            List<UUID> expectedIdsFromA = new ArrayList<>();
            List<UUID> expectedIdsFromB = new ArrayList<>();

            for (int i = 0; i < perInstance; i++) {
                Message sentA = postMessage(portA, roomA, "senderA", "A-" + i);
                expectedIdsFromA.add(sentA.id());
                Message sentB = postMessage(portB, roomA, "senderB", "B-" + i);
                expectedIdsFromB.add(sentB.id());
            }

            int totalExpected = perInstance * 2;
            List<SseEventRecord> eventsA1 = clientA1.collectEvents(totalExpected, 15);
            List<SseEventRecord> eventsA2 = clientA2.collectEvents(totalExpected, 15);

            verifyAllReceivedInSenderOrder(eventsA1, expectedIdsFromA, expectedIdsFromB);
            verifyAllReceivedInSenderOrder(eventsA2, expectedIdsFromA, expectedIdsFromB);

            // Raum B darf innerhalb einer kurzen Wartezeit keine einzige Nachricht aus Raum A erhalten.
            SseEventRecord unexpected = clientB.pollNextEvent(500);
            assertEquals(null, unexpected, "Client in Raum B darf keine Nachricht aus Raum A erhalten");
        } finally {
            clientA1.close();
            clientA2.close();
            clientB.close();
        }
    }

    /**
     * Prueft Szenario S7: Client trennt nach der ersten Nachricht, verpasst 10 Nachrichten
     * und verbindet sich mit Last-Event-ID neu. Er muss exakt die 10 fehlenden Nachrichten
     * in Reihenfolge ohne Duplikate erhalten und danach wieder live weiterlesen.
     */
    @Test
    void replaysMissingMessagesOnReconnectWithLastEventIdAndContinuesLive() throws Exception {
        String roomId = "room-s7-" + UUID.randomUUID();
        JdbcTemplate jdbcTemplate = instanceA.getBean(JdbcTemplate.class);

        SseTestClient initialClient = openSseClient(portA, roomId, null);
        Message firstMessage;
        try {
            assertTrue(initialClient.awaitConnected(5), "Erster Client muss verbunden sein");
            firstMessage = postMessage(portA, roomId, "alice", "Nachricht-0");
            insertIntoDatabase(jdbcTemplate, firstMessage);

            SseEventRecord firstEvent = initialClient.pollNextEvent(5000);
            assertNotNull(firstEvent, "Erste Nachricht muss live ankommen");
            assertEquals(firstMessage.id().toString(), firstEvent.id());
        } finally {
            initialClient.close();
        }

        // Waehrend der Trennung werden 10 Nachrichten gesendet und gespeichert.
        List<UUID> missedIds = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            Message sent = postMessage(portA, roomId, "alice", "Nachricht-" + i);
            insertIntoDatabase(jdbcTemplate, sent);
            missedIds.add(sent.id());
        }

        // Neuverbindung mit Last-Event-ID der ersten Nachricht an Instanz B.
        SseTestClient reconnectedClient = openSseClient(portB, roomId, firstMessage.id().toString());
        try {
            assertTrue(reconnectedClient.awaitConnected(5), "Neuverbundener Client muss verbunden sein");
            List<SseEventRecord> replayed = reconnectedClient.collectEvents(10, 15);
            assertEquals(10, replayed.size(), "Genau die 10 fehlenden Nachrichten muessen nachgeladen werden");

            for (int i = 0; i < 10; i++) {
                assertEquals(missedIds.get(i).toString(), replayed.get(i).id(),
                        "Nachgeladene Nachricht an Position " + i + " muss in Reihenfolge sein");
            }

            // Danach muss derselbe Stream nahtlos neue Live-Nachrichten empfangen.
            Message liveAfter = postMessage(portA, roomId, "alice", "Live-danach");
            SseEventRecord liveEvent = reconnectedClient.pollNextEvent(5000);
            assertNotNull(liveEvent, "Neue Nachricht nach dem Nachladen muss live ankommen");
            assertEquals(liveAfter.id().toString(), liveEvent.id());
        } finally {
            reconnectedClient.close();
        }
    }

    /**
     * Startet eine vollstaendige chat-service-Instanz auf einem zufaelligen freien Port.
     * Kommandozeilen-Argumente ueberschreiben application.yml mit hoechster Prioritaet.
     */
    private static ServletWebServerApplicationContext startInstance() {
        SpringApplicationBuilder builder = new SpringApplicationBuilder(ChatServiceApplication.class);
        return (ServletWebServerApplicationContext) builder.run(
                "--server.port=0",
                "--spring.rabbitmq.host=" + RABBITMQ.getHost(),
                "--spring.rabbitmq.port=" + RABBITMQ.getAmqpPort(),
                "--spring.rabbitmq.username=" + RABBITMQ.getAdminUsername(),
                "--spring.rabbitmq.password=" + RABBITMQ.getAdminPassword(),
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword());
    }

    /**
     * Sendet eine Chat-Nachricht per HTTP POST /messages an die gewaehlte Instanz.
     */
    private Message postMessage(int port, String roomId, String sender, String text) throws Exception {
        String payload = "{\"roomId\":\"" + roomId + "\",\"sender\":\"" + sender
                + "\",\"text\":\"" + text + "\"}";
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/messages"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode(), "POST /messages muss 202 Accepted liefern");
        return objectMapper.readValue(response.body(), Message.class);
    }

    /**
     * Schreibt eine Nachricht direkt in PostgreSQL, um die Persistierung durch den batch-writer
     * im isolierten chat-service-Test nachzubilden.
     */
    private void insertIntoDatabase(JdbcTemplate jdbcTemplate, Message message) {
        String sql = "INSERT INTO message (id, room_id, sender, text, sent_at) "
                   + "VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING";
        jdbcTemplate.update(
                sql,
                message.id(),
                message.roomId(),
                message.sender(),
                message.text(),
                Timestamp.from(message.sentAt()));
    }

    /**
     * Prueft, dass alle erwarteten IDs genau einmal und pro Absender in exakter Reihenfolge
     * im SSE-Stream angekommen sind.
     */
    private void verifyAllReceivedInSenderOrder(List<SseEventRecord> events,
                                                List<UUID> expectedFromA,
                                                List<UUID> expectedFromB) throws Exception {
        int expectedTotal = expectedFromA.size() + expectedFromB.size();
        assertEquals(expectedTotal, events.size(), "Alle Nachrichten muessen ankommen");

        Set<UUID> seen = new HashSet<>();
        List<UUID> actualFromA = new ArrayList<>();
        List<UUID> actualFromB = new ArrayList<>();

        for (SseEventRecord event : events) {
            Message parsed = objectMapper.readValue(event.data(), Message.class);
            assertEquals(parsed.id().toString(), event.id(), "SSE id: muss der Nachrichten-ID entsprechen");
            assertTrue(seen.add(parsed.id()), "Keine Nachricht darf doppelt ankommen");
            if ("senderA".equals(parsed.sender())) {
                actualFromA.add(parsed.id());
            } else if ("senderB".equals(parsed.sender())) {
                actualFromB.add(parsed.id());
            }
        }

        assertEquals(expectedFromA, actualFromA, "Reihenfolge von senderA muss erhalten bleiben");
        assertEquals(expectedFromB, actualFromB, "Reihenfolge von senderB muss erhalten bleiben");
    }

    /**
     * Oeffnet einen asynchronen HTTP-SSE-Client im Hintergrundthread fuer Tests.
     */
    private SseTestClient openSseClient(int port, String roomId, String lastEventId) {
        SseTestClient client = new SseTestClient(port, roomId, lastEventId);
        client.start();
        return client;
    }

    /**
     * Einzelnes gelesenes SSE-Ereignis bestehend aus id- und data-Zeile.
     */
    private record SseEventRecord(String id, String data) {
    }

    /**
     * Einfacher SSE-Leser auf Basis von java.net.http.HttpClient fuer Integrationstests.
     */
    private static class SseTestClient {

        private final int port;
        private final String roomId;
        private final String lastEventId;
        private final BlockingQueue<SseEventRecord> events = new LinkedBlockingQueue<>();
        private final CountDownLatch connectedLatch = new CountDownLatch(1);
        private volatile String contentType = "";
        private volatile InputStream responseStream;
        private Thread readerThread;

        /**
         * Erstellt einen SSE-Testclient fuer eine Instanz und einen Raum.
         */
        private SseTestClient(int port, String roomId, String lastEventId) {
            this.port = port;
            this.roomId = roomId;
            this.lastEventId = lastEventId;
        }

        /**
         * Startet den Hintergrundthread, der den SSE-Stream zeilenweise einliest.
         */
        private void start() {
            readerThread = new Thread(this::readLoop);
            readerThread.setDaemon(true);
            readerThread.start();
        }

        /**
         * Wartet, bis der HTTP-Header empfangen wurde und der Stream offen ist.
         */
        private boolean awaitConnected(long timeoutSeconds) throws InterruptedException {
            return connectedLatch.await(timeoutSeconds, TimeUnit.SECONDS);
        }

        /**
         * Liefert den vom Server gesendeten Content-Type-Header.
         */
        private String getContentType() {
            return contentType;
        }

        /**
         * Wartet auf genau eine SSE-Nachricht innerhalb der angegebenen Millisekunden.
         */
        private SseEventRecord pollNextEvent(long timeoutMs) throws InterruptedException {
            return events.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }

        /**
         * Sammelt eine vorgegebene Anzahl SSE-Ereignisse bis zum Zeitlimit ein.
         */
        private List<SseEventRecord> collectEvents(int expectedCount, long timeoutSeconds)
                throws InterruptedException {
            List<SseEventRecord> collected = new ArrayList<>();
            long deadline = System.currentTimeMillis() + (timeoutSeconds * 1000L);
            while (collected.size() < expectedCount) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                SseEventRecord next = events.poll(remaining, TimeUnit.MILLISECONDS);
                if (next != null) {
                    collected.add(next);
                }
            }
            return collected;
        }

        /**
         * Schliesst den offenen HTTP-Stream und beendet den Lesethread.
         */
        private void close() {
            InputStream stream = responseStream;
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // Beim Schliessen im Test bewusst ignoriert.
                }
            }
            if (readerThread != null) {
                readerThread.interrupt();
            }
        }

        /**
         * Baut die HTTP-Verbindung auf und zerlegt eingehende SSE-Bloecke in SseEventRecord.
         */
        private void readLoop() {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:" + port + "/stream?roomId=" + roomId))
                        .header("Accept", "text/event-stream")
                        .GET();
                if (lastEventId != null) {
                    builder.header("Last-Event-ID", lastEventId);
                }

                HttpResponse<InputStream> response = httpClient.send(
                        builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                contentType = response.headers().firstValue("content-type").orElse("");
                responseStream = response.body();
                connectedLatch.countDown();

                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(responseStream, StandardCharsets.UTF_8));
                String currentId = null;
                String currentData = null;
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("id:")) {
                        currentId = line.substring(3).trim();
                    } else if (line.startsWith("data:")) {
                        currentData = line.substring(5).trim();
                    } else if (line.isEmpty() && currentData != null) {
                        events.offer(new SseEventRecord(currentId, currentData));
                        currentId = null;
                        currentData = null;
                    }
                }
            } catch (Exception ignored) {
                // Beim regulären Schliessen im Test bricht readLine mit IOException ab.
            }
        }
    }
}
