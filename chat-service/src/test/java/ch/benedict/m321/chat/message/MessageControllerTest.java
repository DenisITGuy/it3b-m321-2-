package ch.benedict.m321.chat.message;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Testet die REST-Endpunkte des MessageController isoliert mit MockMvc.
 * Prueft Statuscodes, Validierung und JSON-Format ohne Datenbank oder RabbitMQ.
 */
@WebMvcTest(MessageController.class)
class MessageControllerTest {

    private static final String ROOM_ID = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MessageService messageService;

    /**
     * Prueft, dass GET /messages den Verlauf als JSON-Liste mit HTTP 200 liefert.
     */
    @Test
    void historyReturnsMessagesAsJson() throws Exception {
        Message example = new Message(
                UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001"),
                ROOM_ID,
                "lehrperson",
                "Willkommen im Raum Allgemein.",
                Instant.parse("2026-09-04T08:00:00Z"));
        when(messageService.loadHistory(any(), anyInt())).thenReturn(List.of(example));

        mockMvc.perform(get("/messages").param("roomId", ROOM_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].sender").value("lehrperson"))
                .andExpect(jsonPath("$[0].text").value("Willkommen im Raum Allgemein."));
    }

    /**
     * Prueft, dass POST /messages eine gueltige Nachricht mit 202 Accepted annimmt.
     */
    @Test
    void sendAcceptsMessageAndReturns202() throws Exception {
        Message created = new Message(
                UUID.fromString("bbbbbbbb-0000-0000-0000-000000000001"),
                ROOM_ID,
                "lernende1",
                "Hallo zusammen",
                Instant.parse("2026-09-04T08:05:00Z"));
        when(messageService.sendMessage(any())).thenReturn(created);

        String body = """
                {
                  "roomId": "11111111-1111-1111-1111-111111111111",
                  "sender": "lernende1",
                  "text": "Hallo zusammen"
                }
                """;

        mockMvc.perform(post("/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value("bbbbbbbb-0000-0000-0000-000000000001"))
                .andExpect(jsonPath("$.text").value("Hallo zusammen"));
    }

    /**
     * Prueft, dass POST /messages eine Nachricht mit leerem Text mit HTTP 400 ablehnt.
     */
    @Test
    void sendRejectsBlankText() throws Exception {
        String body = """
                {
                  "roomId": "11111111-1111-1111-1111-111111111111",
                  "sender": "lernende1",
                  "text": "   "
                }
                """;

        mockMvc.perform(post("/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    /**
     * Prueft, dass ein Absendername mit 101 Zeichen mit HTTP 400 abgelehnt wird.
     * Die Spalte sender fasst nur 100 Zeichen; ohne diese Pruefung bekaeme der Client ein 202,
     * obwohl die Nachricht spaeter in chat.dlq landet und nie gespeichert wird.
     */
    @Test
    void sendRejectsTooLongSender() throws Exception {
        String tooLongSender = "n".repeat(101);
        String body = """
                {
                  "roomId": "allgemein",
                  "sender": "%s",
                  "text": "Hallo"
                }
                """.formatted(tooLongSender);

        mockMvc.perform(post("/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    /**
     * Prueft, dass eine Raum-Kennung mit 101 Zeichen mit HTTP 400 abgelehnt wird.
     * Fuer room_id gilt in der Datenbank dieselbe Grenze von 100 Zeichen.
     */
    @Test
    void sendRejectsTooLongRoomId() throws Exception {
        String tooLongRoomId = "r".repeat(101);
        String body = """
                {
                  "roomId": "%s",
                  "sender": "lernende1",
                  "text": "Hallo"
                }
                """.formatted(tooLongRoomId);

        mockMvc.perform(post("/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    /**
     * Prueft, dass das NUL-Zeichen in jedem Textfeld mit HTTP 400 abgelehnt wird.
     * PostgreSQL kann es nicht speichern; ohne diese Pruefung bekaeme der Client ein 202,
     * obwohl die Nachricht spaeter in chat.dlq landet.
     */
    @Test
    void sendRejectsNulCharacterInEveryField() throws Exception {
        // \\u0000 steht im JSON als Zeichenfolge; erst Jackson macht daraus das NUL-Zeichen.
        List<String> bodies = List.of(
                "{\"roomId\":\"all\\u0000gemein\",\"sender\":\"denis\",\"text\":\"Hallo\"}",
                "{\"roomId\":\"allgemein\",\"sender\":\"de\\u0000nis\",\"text\":\"Hallo\"}",
                "{\"roomId\":\"allgemein\",\"sender\":\"denis\",\"text\":\"Hal\\u0000lo\"}");

        for (String body : bodies) {
            mockMvc.perform(post("/messages")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    /**
     * Prueft die Grenze selbst: genau 100 Zeichen passen in die Datenbank und sind erlaubt.
     */
    @Test
    void sendAcceptsSenderWithExactly100Characters() throws Exception {
        String longestSender = "n".repeat(100);
        String body = """
                {
                  "roomId": "allgemein",
                  "sender": "%s",
                  "text": "Hallo"
                }
                """.formatted(longestSender);

        mockMvc.perform(post("/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted());
    }
}
