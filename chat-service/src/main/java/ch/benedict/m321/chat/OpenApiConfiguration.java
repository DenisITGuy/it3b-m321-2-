package ch.benedict.m321.chat;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Setzt Titel, Version und Beschreibung fuer die Swagger-Dokumentation.
 * Ohne diese Konfiguration wuerde springdoc nur einen generischen Standardtitel anzeigen.
 */
@Configuration
public class OpenApiConfiguration {

    /**
     * Erzeugt das OpenAPI-Kopfobjekt fuer die automatische Schnittstellenbeschreibung.
     * springdoc kombiniert diese Angaben mit den Annotationen an den Controllern.
     */
    @Bean
    public OpenAPI chatOpenApi() {
        Info info = new Info();
        info.setTitle("Chat-Service API");
        info.setVersion("0.2.0");
        info.setDescription(
                "REST- und SSE-Schnittstelle des chat-service (Modul M321). "
                + "Neue Nachrichten werden auf den Fanout-Exchange publiziert und ueber "
                + "instanzeigene Live-Queues per Server-Sent Events zugestellt.");

        OpenAPI documentation = new OpenAPI();
        documentation.setInfo(info);
        return documentation;
    }
}
