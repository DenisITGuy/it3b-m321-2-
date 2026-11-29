package ch.benedict.m321.chat.rabbit;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Konfiguriert Exchange, Persistenz-Queue, Dead-Letter-Queue und die instanzeigene
 * Live-Queue in RabbitMQ. Jede laufende Instanz des chat-service erhaelt ihre eigene
 * fluechtige Live-Queue am Fanout-Exchange, damit alle Instanzen jede Nachricht sehen.
 */
@Configuration
public class RabbitConfiguration {

    /** Name des Fanout-Exchange, auf den jede neue Nachricht publiziert wird. */
    public static final String EXCHANGE_NAME = "chat.messages";

    /** Name der dauerhaften Queue fuer den batch-writer. */
    public static final String PERSIST_QUEUE_NAME = "chat.persist";

    /** Name der Dead-Letter-Queue fuer unlesbare oder dauerhaft fehlerhafte Nachrichten. */
    public static final String DLQ_NAME = "chat.dlq";

    /** Praefix fuer die fluechtige Live-Queue jeder chat-service-Instanz. */
    public static final String LIVE_QUEUE_PREFIX = "chat.live.";

    /**
     * Deklariert den dauerhaften Fanout-Exchange. Ein Fanout-Exchange kopiert jede
     * Nachricht an alle gebundenen Queues, unabhaengig vom Routing-Key.
     */
    @Bean
    public FanoutExchange chatExchange() {
        return new FanoutExchange(EXCHANGE_NAME, true, false);
    }

    /**
     * Deklariert die dauerhafte Dead-Letter-Queue. Nachrichten, die nicht verarbeitet
     * werden koennen, werden von RabbitMQ dorthin weitergeleitet.
     */
    @Bean
    public Queue deadLetterQueue() {
        return new Queue(DLQ_NAME, true, false, false);
    }

    /**
     * Deklariert die dauerhafte Quorum-Queue chat.persist mit identischen Argumenten
     * wie im batch-writer. Dadurch gehen Nachrichten auch dann nicht verloren, wenn der
     * batch-writer beim Start noch nicht laeuft oder voruebergehend gestoppt ist.
     */
    @Bean
    public Queue persistQueue(@Value("${app.persist.delivery-limit:5}") int deliveryLimit) {
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("x-queue-type", "quorum");
        arguments.put("x-dead-letter-exchange", "");
        arguments.put("x-dead-letter-routing-key", DLQ_NAME);
        arguments.put("x-delivery-limit", deliveryLimit);
        return new Queue(PERSIST_QUEUE_NAME, true, false, false, arguments);
    }

    /**
     * Bindet die Persistenz-Queue an den Fanout-Exchange. Jede publizierte Nachricht
     * landet damit automatisch als dauerhafte Kopie in chat.persist.
     */
    @Bean
    public Binding persistBinding(@Qualifier("persistQueue") Queue persistQueue,
                                  FanoutExchange chatExchange) {
        return BindingBuilder.bind(persistQueue).to(chatExchange);
    }

    /**
     * Erzeugt einen eindeutigen Queue-Namen fuer diese Instanz des chat-service.
     * Dadurch koennen beliebig viele Instanzen parallel laufen, ohne sich Nachrichten wegzunehmen.
     */
    @Bean
    public String liveQueueName() {
        String shortId = UUID.randomUUID().toString().substring(0, 8);
        return LIVE_QUEUE_PREFIX + shortId;
    }

    /**
     * Deklariert die instanzeigene Live-Queue als nicht dauerhaft und auto-delete.
     * Begrenzung per x-max-length und x-overflow=drop-head schuetzt den Broker, wenn eine
     * Instanz haengt oder pausiert ist; beim Beenden verschwindet die Queue automatisch.
     */
    @Bean
    public Queue liveQueue(@Qualifier("liveQueueName") String liveQueueName,
                           @Value("${app.live.queue-max-length:950}") int maxLength,
                           @Value("${app.live.queue-ttl-ms:30000}") int messageTtlMs) {
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("x-max-length", maxLength);
        arguments.put("x-overflow", "drop-head");
        arguments.put("x-message-ttl", messageTtlMs);
        // durable=false, exclusive=false, autoDelete=true: verschwindet sofort beim Trennen des Consumers.
        return new Queue(liveQueueName, false, false, true, arguments);
    }

    /**
     * Bindet die instanzeigene Live-Queue an den Fanout-Exchange.
     * So erhaelt diese Instanz eine Kopie jeder Nachricht, auch wenn sie an einer anderen Instanz ankam.
     */
    @Bean
    public Binding liveBinding(@Qualifier("liveQueue") Queue liveQueue,
                               FanoutExchange chatExchange) {
        return BindingBuilder.bind(liveQueue).to(chatExchange);
    }

    /**
     * Konfiguriert die Listener-Factory fuer die Live-Zustellung.
     * Genau ein Consumer-Thread garantiert die Reihenfolge pro Absender; kleiner Prefetch
     * begrenzt die unbestaetigten Nachrichten, sodass ready + unacked nie ueber 1000 steigt.
     */
    @Bean
    public SimpleRabbitListenerContainerFactory liveListenerContainerFactory(
            ConnectionFactory connectionFactory,
            @Value("${app.live.queue-prefetch:50}") int prefetchCount) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setConcurrentConsumers(1);
        factory.setMaxConcurrentConsumers(1);
        factory.setPrefetchCount(prefetchCount);
        factory.setDefaultRequeueRejected(false);
        return factory;
    }

    /**
     * Wandelt Java-Objekte beim Publizieren in lesbares JSON mit ISO-8601-Zeitstempeln um.
     * Es wird der von Spring Boot konfigurierte ObjectMapper wiederverwendet.
     */
    @Bean
    public Jackson2JsonMessageConverter jsonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }
}
