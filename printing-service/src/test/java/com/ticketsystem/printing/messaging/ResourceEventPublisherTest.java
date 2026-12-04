package com.ticketsystem.printing.messaging;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ResourceEventPublisherTest {

    @Test
    void publishesEventWithUniqueIdempotencyKeyAsMessageId() {
        RabbitTemplate template = mock(RabbitTemplate.class);
        ResourceEventPublisher publisher = new ResourceEventPublisher(template);

        publisher.publishTonerLow(5);
        publisher.publishTonerLow(5);

        ArgumentCaptor<ResourceLowEvent> events = ArgumentCaptor.forClass(ResourceLowEvent.class);
        ArgumentCaptor<MessagePostProcessor> processors = ArgumentCaptor.forClass(MessagePostProcessor.class);
        verify(template, times(2)).convertAndSend(eq(RabbitMQConfig.RESOURCE_EVENTS_EXCHANGE),
                eq(RabbitMQConfig.TONER_LOW_ROUTING_KEY), events.capture(), processors.capture());

        ResourceLowEvent first = events.getAllValues().get(0);
        ResourceLowEvent second = events.getAllValues().get(1);
        assertNotNull(first.getEventId());
        assertNotNull(first.getOccurredAt());
        assertNotEquals(first.getEventId(), second.getEventId());
        assertEquals(ResourceLowEvent.Resource.TONER, first.getResource());
        assertEquals(5, first.getCurrentLevel());

        Message message = processors.getAllValues().get(0).postProcessMessage(new Message(new byte[0], new MessageProperties()));
        assertEquals(first.getEventId(), message.getMessageProperties().getMessageId());
    }

    @Test
    void routesPaperEventsToPaperRoutingKey() {
        RabbitTemplate template = mock(RabbitTemplate.class);
        new ResourceEventPublisher(template).publishPaperLow(3);

        verify(template).convertAndSend(eq(RabbitMQConfig.RESOURCE_EVENTS_EXCHANGE),
                eq(RabbitMQConfig.PAPER_LOW_ROUTING_KEY), any(ResourceLowEvent.class), any(MessagePostProcessor.class));
    }
}
