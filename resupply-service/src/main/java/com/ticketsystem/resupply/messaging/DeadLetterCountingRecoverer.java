package com.ticketsystem.resupply.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;

/**
 * Final step for a message whose retries are exhausted: records
 * {@code resupply_dead_lettered_total{resource}} and rejects the message
 * without requeue, which makes RabbitMQ route it to the dead-letter queue.
 */
public class DeadLetterCountingRecoverer implements MessageRecoverer {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterCountingRecoverer.class);

    private final MeterRegistry registry;
    private final MessageRecoverer delegate = new RejectAndDontRequeueRecoverer();

    public DeadLetterCountingRecoverer(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void recover(Message message, Throwable cause) {
        String resource = resourceFrom(message.getMessageProperties().getReceivedRoutingKey());
        log.error("Retries exhausted for message {} ({}); dead-lettering. Cause: {}",
                message.getMessageProperties().getMessageId(), resource,
                cause.getCause() != null ? cause.getCause().getMessage() : cause.getMessage());
        registry.counter("resupply_dead_lettered_total", "resource", resource).increment();
        delegate.recover(message, cause);
    }

    /** "resource.toner.low" -> "toner"; anything unexpected -> "unknown". */
    static String resourceFrom(String routingKey) {
        if (routingKey != null) {
            String[] parts = routingKey.split("\\.");
            if (parts.length == 3) {
                return parts[1];
            }
        }
        return "unknown";
    }
}
