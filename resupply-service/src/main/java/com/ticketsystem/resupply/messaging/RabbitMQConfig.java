package com.ticketsystem.resupply.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topology:
 * <pre>
 * resource-events (topic) --resource.*.low--> resupply.resource-events
 *                                                   | rejected after retries
 *                                                   v
 * resource-events.dlx (direct) --resupply.resource-events.dlq--> resupply.resource-events.dlq
 * </pre>
 * Retries with exponential backoff are configured in application.properties
 * (spring.rabbitmq.listener.simple.retry.*). When they are exhausted the
 * {@link DeadLetterCountingRecoverer} counts the message and rejects it
 * without requeue, so the broker routes it to the DLQ via the DLX.
 */
@Configuration
public class RabbitMQConfig {

    public static final String RESOURCE_EVENTS_EXCHANGE = "resource-events";
    public static final String RESOURCE_EVENTS_QUEUE = "resupply.resource-events";
    public static final String RESOURCE_LOW_ROUTING_PATTERN = "resource.*.low";

    public static final String DEAD_LETTER_EXCHANGE = "resource-events.dlx";
    public static final String DEAD_LETTER_QUEUE = "resupply.resource-events.dlq";

    @Bean
    public TopicExchange resourceEventsExchange() {
        return new TopicExchange(RESOURCE_EVENTS_EXCHANGE);
    }

    @Bean
    public Queue resourceEventsQueue() {
        return QueueBuilder.durable(RESOURCE_EVENTS_QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(DEAD_LETTER_QUEUE)
                .build();
    }

    @Bean
    public Binding resourceEventsBinding(Queue resourceEventsQueue, TopicExchange resourceEventsExchange) {
        return BindingBuilder.bind(resourceEventsQueue)
                .to(resourceEventsExchange)
                .with(RESOURCE_LOW_ROUTING_PATTERN);
    }

    @Bean
    public DirectExchange deadLetterExchange() {
        return new DirectExchange(DEAD_LETTER_EXCHANGE);
    }

    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding deadLetterBinding(Queue deadLetterQueue, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(DEAD_LETTER_QUEUE);
    }

    /**
     * Picked up by Spring Boot's listener container factory and invoked once
     * the retry attempts for a message are exhausted.
     */
    @Bean
    public MessageRecoverer deadLetterCountingRecoverer(MeterRegistry registry) {
        return new DeadLetterCountingRecoverer(registry);
    }

    @Bean
    public MessageConverter jsonMessageConverter(ObjectMapper objectMapper) {
        // Spring Boot's ObjectMapper: handles java.time (occurredAt) and ignores unknown fields
        return new Jackson2JsonMessageConverter(objectMapper);
    }
}
