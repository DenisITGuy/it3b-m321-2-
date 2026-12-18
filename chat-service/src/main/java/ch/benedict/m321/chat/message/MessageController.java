package ch.benedict.m321.chat.message;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST-Controller fuer Chat-Nachrichten unter /messages und /api/messages.
 * Validiert eingehende Anfragen an der Dienstgrenze und delegiert die Arbeit an den MessageService.
 */
@RestController
@RequestMapping({"/messages", "/api/messages"})
@Tag(name = "Nachrichten", description = "Nachrichten senden und den Verlauf eines Raums lesen")
public class MessageController {

    private static final Logger log = LoggerFactory.getLogger(MessageController.class);

    /** Obergrenze fuer limit, damit einzelne Anfragen die Datenbank nicht ueberlasten. */
    private static final int MAX_LIMIT = 100;

    /** So viele Zeichen fassen die Spalten room_id und sender (VARCHAR(100) in db/01-schema.sql). */
    private static final int MAX_NAME_LENGTH = 100;

    private final MessageService messageService;

    /**
     * Verbindet den Controller mit der Fachlogik im MessageService.
     * Der Controller greift niemals direkt auf RabbitMQ oder die Datenbank zu.
     */
    public MessageController(MessageService messageService) {
        this.messageService = messageService;
    }

    /**
     * Liefert die letzten Nachrichten eines Raums aus der Datenbank.
     * Lehnt ungueltige Raum-IDs oder Grenzen ausserhalb von 1 bis 100 mit HTTP 400 ab.
     */
    @Operation(
            summary = "Verlauf eines Raums lesen",
            description = "Gibt die letzten Nachrichten eines Raums zurueck, neueste zuerst.")
    @ApiResponse(responseCode = "200", description = "Verlauf des Raums")
    @ApiResponse(responseCode = "400", description = "roomId fehlt oder limit ungueltig")
    @GetMapping
    public List<Message> history(
            @Parameter(description = "Kennung des Raums", required = true)
            @RequestParam String roomId,

            @Parameter(description = "Hoechstanzahl Nachrichten (1 bis 100)", example = "50")
            @RequestParam(defaultValue = "50") int limit) {

        if (roomId == null || roomId.isBlank()) {
            log.warn("Verlaufsabfrage ohne roomId abgelehnt");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "roomId fehlt");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            log.warn("Ungueltiges limit {} fuer Raum {} abgelehnt", limit, roomId);
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "limit muss zwischen 1 und " + MAX_LIMIT + " liegen");
        }

        List<Message> history = messageService.loadHistory(roomId, limit);
        log.debug("Verlauf geliefert: Raum {}, {} Nachrichten", roomId, history.size());
        return history;
    }

    /**
     * Nimmt eine neue Nachricht entgegen und publiziert sie auf den Fanout-Exchange.
     * Antwortet bewusst mit 202 Accepted statt 201 Created, weil das dauerhafte Speichern
     * asynchron durch den batch-writer erfolgt.
     */
    @Operation(
            summary = "Nachricht senden",
            description = "Publiziert eine Nachricht auf den Fanout-Exchange chat.messages.")
    @ApiResponse(responseCode = "202", description = "Nachricht angenommen und publiziert")
    @ApiResponse(responseCode = "400", description = "Pflichtfeld fehlt, ist leer, zu lang oder enthaelt ein NUL-Zeichen")
    @PostMapping
    public ResponseEntity<Message> send(@RequestBody NewMessage incoming) {
        if (incoming == null) {
            log.warn("Leerer Request-Body bei POST /messages abgelehnt");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nachricht fehlt");
        }
        if (incoming.roomId() == null || incoming.roomId().isBlank()) {
            log.warn("Sendeanfrage ohne roomId abgelehnt");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "roomId fehlt");
        }
        if (incoming.sender() == null || incoming.sender().isBlank()) {
            log.warn("Sendeanfrage ohne sender fuer Raum {} abgelehnt", incoming.roomId());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sender fehlt");
        }
        if (incoming.text() == null || incoming.text().isBlank()) {
            log.warn("Sendeanfrage mit leerem Text fuer Raum {} abgelehnt", incoming.roomId());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "text darf nicht leer sein");
        }
        // Zu lange Werte schon hier ablehnen: Nach dem 202 wuerde die Datenbank sie verweigern und
        // der batch-writer legte die Nachricht in chat.dlq. Der Client erfuehre davon nichts.
        if (incoming.roomId().length() > MAX_NAME_LENGTH) {
            log.warn("Sendeanfrage mit zu langer roomId abgelehnt");
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "roomId darf hoechstens " + MAX_NAME_LENGTH + " Zeichen haben");
        }
        if (incoming.sender().length() > MAX_NAME_LENGTH) {
            log.warn("Sendeanfrage mit zu langem sender fuer Raum {} abgelehnt", incoming.roomId());
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "sender darf hoechstens " + MAX_NAME_LENGTH + " Zeichen haben");
        }

        rejectNulCharacter("roomId", incoming.roomId());
        rejectNulCharacter("sender", incoming.sender());
        rejectNulCharacter("text", incoming.text());

        Message published = messageService.sendMessage(incoming);
        return ResponseEntity.accepted().body(published);
    }

    /**
     * Lehnt einen Wert mit HTTP 400 ab, wenn er das NUL-Zeichen (Zeichen Nummer 0) enthaelt.
     * PostgreSQL kann es in keinem Textfeld speichern; nach dem 202 landete die Nachricht sonst
     * in chat.dlq, obwohl sie live schon alle gesehen haben.
     */
    private void rejectNulCharacter(String fieldName, String value) {
        // indexOf liefert die Position des Zeichens oder -1, wenn es nicht vorkommt.
        int position = value.indexOf('\0');
        if (position >= 0) {
            log.warn("Sendeanfrage mit NUL-Zeichen im Feld {} abgelehnt", fieldName);
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, fieldName + " enthaelt ein ungueltiges Zeichen");
        }
    }
}
