package com.ticketsystem.resupply.messaging;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DeadLetterCountingRecovererTest {

    @Test
    void countsAndRejectsWithoutRequeue() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MessageProperties props = new MessageProperties();
        props.setReceivedRoutingKey("resource.paper.low");
        Message message = new Message(new byte[0], props);

        // RejectAndDontRequeueRecoverer wraps the reject signal; the container
        // inspects the cause chain and nacks with requeue=false -> DLX -> DLQ.
        Exception thrown = assertThrows(Exception.class,
                () -> new DeadLetterCountingRecoverer(registry).recover(message, new RuntimeException("boom")));
        assertInstanceOf(AmqpRejectAndDontRequeueException.class, thrown.getCause());

        assertEquals(1.0, registry.counter("resupply_dead_lettered_total", "resource", "paper").count());
    }

    @Test
    void extractsResourceFromRoutingKey() {
        assertEquals("toner", DeadLetterCountingRecoverer.resourceFrom("resource.toner.low"));
        assertEquals("unknown", DeadLetterCountingRecoverer.resourceFrom(null));
        assertEquals("unknown", DeadLetterCountingRecoverer.resourceFrom("weird"));
    }
}
