package ch.benedict.m321.chat.stream;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE-Endpunkt fuer die Live-Zustellung von Chat-Nachrichten unter GET /stream.
 * Clients abonnieren einen Raum und koennen nach einem Verbindungsabbruch mit dem
 * Header Last-Event-ID genau die verpassten Nachrichten nachholen.
 */
@RestController
@Tag(name = "Live-Stream", description = "Server-Sent Events fuer Chat-Nachrichten in Echtzeit")
public class StreamController {

    private static final Logger log = LoggerFactory.getLogger(StreamController.class);

    private final StreamBroker streamBroker;

    /**
     * Verbindet den Controller mit dem StreamBroker zur Verwaltung offener SSE-Verbindungen.
     */
    public StreamController(StreamBroker streamBroker) {
        this.streamBroker = streamBroker;
    }

    /**
     * Oeffnet einen dauerhaften SSE-Datenstrom (Content-Type: text/event-stream) fuer einen Raum.
     * Jedes Ereignis traegt die Nachrichten-ID im Feld id: und das JSON-Objekt im Feld data:.
     */
    @Operation(
            summary = "Live-Nachrichten eines Raums abonnieren",
            description = "Liefert eingehende Nachrichten per Server-Sent Events. "
                        + "Optionaler Header Last-Event-ID holt verpasste Nachrichten nach.")
    @ApiResponse(responseCode = "200", description = "SSE-Stream geoeffnet")
    @ApiResponse(responseCode = "400", description = "roomId fehlt oder Last-Event-ID ist keine gueltige UUID")
    @GetMapping(value = {"/stream", "/api/stream"}, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @Parameter(description = "Kennung des Raums", required = true)
            @RequestParam String roomId,

            @Parameter(description = "UUID der zuletzt empfangenen Nachricht fuer lueckenloses Nachladen")
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventIdHeader,

            @Parameter(description = "Wie Last-Event-ID, aber als Parameter in der Adresse. "
                                   + "Fuer Browser, die beim Oeffnen keinen Header setzen koennen. "
                                   + "Ist der Header gesetzt, gilt der Header.")
            @RequestParam(value = "lastEventId", required = false) String lastEventIdParameter) {

        if (roomId == null || roomId.isBlank()) {
            log.warn("SSE-Anfrage ohne roomId abgelehnt");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "roomId fehlt");
        }

        String chosenLastEventId = chooseLastEventId(lastEventIdHeader, lastEventIdParameter);
        UUID lastEventId = parseLastEventId(chosenLastEventId);
        return streamBroker.subscribe(roomId, lastEventId);
    }

    /**
     * Waehlt, welche letzte ID gilt: der Header, wenn er gesetzt ist, sonst der Parameter.
     * Den Header schickt der Browser nur bei seiner eigenen Neuverbindung; die Web-Oberflaeche
     * muss nach einem endgueltigen Abbruch selbst neu verbinden und kann dann nur den Parameter nutzen.
     */
    private String chooseLastEventId(String headerValue, String parameterValue) {
        if (headerValue != null && !headerValue.isBlank()) {
            return headerValue;
        }
        return parameterValue;
    }

    /**
     * Prueft und wandelt den optionalen Header Last-Event-ID in eine UUID um.
     * Ungueltige Werte werden an der API-Grenze mit HTTP 400 abgewiesen.
     */
    private UUID parseLastEventId(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(headerValue.trim());
        } catch (IllegalArgumentException ex) {
            log.warn("Ungueltige Last-Event-ID '{}' abgelehnt", headerValue);
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Last-Event-ID muss eine gueltige UUID sein");
        }
    }
}
