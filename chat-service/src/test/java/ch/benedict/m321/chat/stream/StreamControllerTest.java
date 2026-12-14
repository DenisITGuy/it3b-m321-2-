package ch.benedict.m321.chat.stream;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Testet, wie der StreamController die letzte bekannte Nachrichten-ID entgegennimmt.
 * Gebraucht wird das fuer die Web-Oberflaeche: Ein neu geoeffnetes EventSource im Browser kann
 * keinen Header setzen und schickt die ID deshalb als Parameter lastEventId in der Adresse mit.
 */
@WebMvcTest(StreamController.class)
class StreamControllerTest {

    private static final UUID ERSTE_ID = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID ZWEITE_ID = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StreamBroker streamBroker;

    /**
     * Der echte StreamBroker ist ersetzt. Damit der Controller trotzdem etwas zurueckgeben kann,
     * liefert der Ersatz bei jedem Abonnieren einen leeren SseEmitter.
     */
    @BeforeEach
    void ersatzBrokerLiefertLeerenStream() {
        when(streamBroker.subscribe(anyString(), any())).thenReturn(new SseEmitter());
    }

    /**
     * Prueft, dass die ID aus dem Parameter lastEventId beim StreamBroker ankommt.
     */
    @Test
    void lastEventIdAsQueryParameterIsPassedToBroker() throws Exception {
        mockMvc.perform(get("/api/stream")
                        .param("roomId", "allgemein")
                        .param("lastEventId", ERSTE_ID.toString()))
                .andExpect(status().isOk());

        verify(streamBroker).subscribe("allgemein", ERSTE_ID);
    }

    /**
     * Prueft, dass der Header Last-Event-ID Vorrang vor dem Parameter hat. Den Header setzt der
     * Browser bei seiner eigenen Neuverbindung; er ist immer der aktuellere Wert.
     */
    @Test
    void headerWinsOverQueryParameter() throws Exception {
        mockMvc.perform(get("/api/stream")
                        .param("roomId", "allgemein")
                        .param("lastEventId", ZWEITE_ID.toString())
                        .header("Last-Event-ID", ERSTE_ID.toString()))
                .andExpect(status().isOk());

        verify(streamBroker).subscribe("allgemein", ERSTE_ID);
    }

    /**
     * Prueft, dass ein ungueltiger Parameter wie ein ungueltiger Header mit 400 abgelehnt wird
     * und gar kein Stream geoeffnet wird.
     */
    @Test
    void invalidQueryParameterIsRejected() throws Exception {
        mockMvc.perform(get("/api/stream")
                        .param("roomId", "allgemein")
                        .param("lastEventId", "kaputt"))
                .andExpect(status().isBadRequest());

        verify(streamBroker, never()).subscribe(anyString(), any());
    }
}
