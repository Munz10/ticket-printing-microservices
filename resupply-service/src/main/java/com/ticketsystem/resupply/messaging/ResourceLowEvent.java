package com.ticketsystem.resupply.messaging;

import java.time.Instant;

/**
 * Mirrors printing-service's ResourceLowEvent. Published when toner or
 * paper drops to/below its minimum threshold. {@code eventId} is the
 * idempotency key used to skip duplicate deliveries.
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
