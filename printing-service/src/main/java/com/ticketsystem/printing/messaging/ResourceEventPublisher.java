package com.ticketsystem.printing.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes ResourceLowEvent messages to the resource-events exchange.
 * Each event gets a unique eventId, which is also set as the AMQP
 * message-id so consumers (and tools like the management UI) can
 * deduplicate without parsing the body.
 */
@Component
public class ResourceEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ResourceEventPublisher.class);

    private final RabbitTemplate rabbitTemplate;

    public ResourceEventPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void publishTonerLow(int currentLevel) {
        publish(RabbitMQConfig.TONER_LOW_ROUTING_KEY, ResourceLowEvent.of(ResourceLowEvent.Resource.TONER, currentLevel));
    }

    public void publishPaperLow(int currentLevel) {
        publish(RabbitMQConfig.PAPER_LOW_ROUTING_KEY, ResourceLowEvent.of(ResourceLowEvent.Resource.PAPER, currentLevel));
    }

    private void publish(String routingKey, ResourceLowEvent event) {
        log.info("Publishing {} low event (eventId={}, level={})",
                event.getResource(), event.getEventId(), event.getCurrentLevel());
        rabbitTemplate.convertAndSend(RabbitMQConfig.RESOURCE_EVENTS_EXCHANGE, routingKey, event, message -> {
            message.getMessageProperties().setMessageId(event.getEventId());
            return message;
        });
    }
}
