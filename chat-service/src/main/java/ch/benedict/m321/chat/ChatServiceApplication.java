package ch.benedict.m321.chat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Startpunkt des chat-service. Spring Boot faehrt von hier aus den eingebauten Webserver
 * hoch und durchsucht dieses Paket samt Unterpaketen nach verwalteten Komponenten.
 */
@SpringBootApplication
public class ChatServiceApplication {

    /**
     * Startet die Spring-Boot-Anwendung mit den uebergebenen Programmargumenten.
     * Alle Beans, der Webserver und die RabbitMQ-Verbindung werden dadurch aufgebaut.
     */
    public static void main(String[] args) {
        SpringApplication.run(ChatServiceApplication.class, args);
    }
}
