package ch.benedict.m321.batch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Startpunkt des batch-writer. Der Dienst laeuft ohne eigenen Webserver und ist der
 * einzige Dienst der Chat-App, der gebuendelt in die Tabelle message schreibt.
 */
@SpringBootApplication
public class BatchWriterApplication {

    /**
     * Startet die Spring-Boot-Anwendung und baut die Verbindungen zu RabbitMQ und PostgreSQL auf.
     */
    public static void main(String[] args) {
        SpringApplication.run(BatchWriterApplication.class, args);
    }
}
