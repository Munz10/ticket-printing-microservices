package com.ticketsystem.printing.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * Published to RabbitMQ when toner or paper drops to/below its minimum
 * threshold. Consumed by resupply-service to trigger a refill.
 *
 * Every event carries a unique {@code eventId} (also set as the AMQP
 * message-id) so consumers can deduplicate redeliveries: RabbitMQ gives
 * at-least-once delivery, so the same event may arrive more than once.
 */
public class ResourceLowEvent {

    public enum Resource { TONER, PAPER }

    private String eventId;
    private Resource resource;
    private int currentLevel;
    private Instant occurredAt;

    public ResourceLowEvent() {
    }

    public ResourceLowEvent(String eventId, Resource resource, int currentLevel, Instant occurredAt) {
        this.eventId = eventId;
        this.resource = resource;
        this.currentLevel = currentLevel;
        this.occurredAt = occurredAt;
    }

    /**
     * Creates a new event with a freshly generated idempotency key.
     */
    public static ResourceLowEvent of(Resource resource, int currentLevel) {
        return new ResourceLowEvent(UUID.randomUUID().toString(), resource, currentLevel, Instant.now());
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public Resource getResource() {
        return resource;
    }

    public void setResource(Resource resource) {
        this.resource = resource;
    }

    public int getCurrentLevel() {
        return currentLevel;
    }

    public void setCurrentLevel(int currentLevel) {
        this.currentLevel = currentLevel;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }
}
