package ch.benedict.m321.chat.message;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Eingabedaten beim Senden einer neuen Nachricht ueber POST /messages.
 * Die Felder id und sentAt werden bewusst nicht vom Client uebernommen, sondern vom Server vergeben.
 */
public record NewMessage(

        @Schema(description = "Kennung des Zielraums",
                example = "11111111-1111-1111-1111-111111111111")
        String roomId,

        @Schema(description = "Benutzername des Absenders (Platzhalter bis Keycloak)",
                example = "lernende1")
        String sender,

        @Schema(description = "Inhalt der Nachricht", example = "Hallo zusammen")
        String text) {
}
