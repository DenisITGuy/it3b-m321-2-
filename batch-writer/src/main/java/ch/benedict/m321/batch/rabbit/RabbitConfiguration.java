package ch.benedict.m321.batch.rabbit;

import java.util.HashMap;
import java.util.Map;

import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Deklariert die RabbitMQ-Topologie fuer den Schreibweg (Exchange, chat.persist, chat.dlq)
 * und konfiguriert den Consumer-seitigen Batch-Listener mit manuellem ACK.
 */
@Configuration
public class RabbitConfiguration {

    /** Name des Fanout-Exchange, auf den der chat-service publiziert. */
    public static final String EXCHANGE_NAME = "chat.messages";

    /** Name der dauerhaften Persistenz-Queue fuer den batch-writer. */
    public static final String PERSIST_QUEUE_NAME = "chat.persist";

    /** Name der Dead-Letter-Queue fuer dauerhaft nicht verarbeitbare Nachrichten. */
    public static final String DLQ_NAME = "chat.dlq";

    /**
     * Deklariert denselben dauerhaften Fanout-Exchange wie im chat-service.
     * Dadurch kann der batch-writer unabhaengig von der Startreihenfolge hochfahren.
     */
    @Bean
    public FanoutExchange chatExchange() {
        return new FanoutExchange(EXCHANGE_NAME, true, false);
    }

    /**
     * Deklariert die dauerhafte Dead-Letter-Queue fuer unlesbare oder kaputte Nachrichten.
     */
    @Bean
    public Queue deadLetterQueue() {
        return new Queue(DLQ_NAME, true, false, false);
    }

    /**
     * Deklariert die dauerhafte Quorum-Queue chat.persist mit identischen Argumenten
     * wie im chat-service. Bei Ablehnung ohne Requeue oder nach ueberschrittenem
     * x-delivery-limit verschiebt RabbitMQ die Nachricht in chat.dlq.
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
     * Bindet chat.persist an den Fanout-Exchange chat.messages.
     */
    @Bean
    public Binding persistBinding(@Qualifier("persistQueue") Queue persistQueue,
                                  FanoutExchange chatExchange) {
        return BindingBuilder.bind(persistQueue).to(chatExchange);
    }

    /**
     * Konfiguriert den Batch-Consumer fuer chat.persist.
     * Sammelt bis zu batchSize Nachrichten oder wartet maximal receiveTimeoutMs,
     * bevor das gesamte Paket an den Listener uebergeben wird. Prefetch ist mindestens
     * so gross wie batchSize, damit der Consumer ein volles Paket sammeln kann.
     */
    @Bean
    public SimpleRabbitListenerContainerFactory batchListenerContainerFactory(
            ConnectionFactory connectionFactory,
            @Value("${app.batch.size:500}") int batchSize,
            @Value("${app.batch.receive-timeout-ms:200}") long receiveTimeoutMs,
            @Value("${app.batch.prefetch-count:500}") int prefetchCount) {
        int effectivePrefetch = prefetchCount;
        if (effectivePrefetch < batchSize) {
            effectivePrefetch = batchSize;
        }

        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setBatchListener(true);
        factory.setConsumerBatchEnabled(true);
        factory.setBatchSize(batchSize);
        factory.setReceiveTimeout(receiveTimeoutMs);
        factory.setPrefetchCount(effectivePrefetch);
        // Manuelles ACK: erst nach erfolgreichem Datenbank-Commit bestaetigen.
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setConcurrentConsumers(1);
        factory.setMaxConcurrentConsumers(1);
        return factory;
    }
}
