package com.ticketsystem.resupply.messaging;

import com.ticketsystem.resupply.idempotency.ProcessedEventStore;
import com.ticketsystem.resupply.model.MachineStatus;
import com.ticketsystem.resupply.service.PrintingServiceClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/**
 * Reacts to ResourceLowEvent messages published by printing-service and
 * triggers the corresponding refill. This is the event-driven equivalent
 * of the technician threads in the original concurrent-ticket-system
 * project - instead of polling, resupply-service is notified immediately
 * when toner or paper runs low.
 *
 * Delivery is at-least-once, so the listener is idempotent: an event whose
 * eventId has already been processed is acknowledged and skipped.
 */
@Component
public class ResourceLowEventListener {

    private static final Logger log = LoggerFactory.getLogger(ResourceLowEventListener.class);

    private final PrintingServiceClient client;
    private final ProcessedEventStore processedEvents;
    private final MeterRegistry registry;

    public ResourceLowEventListener(PrintingServiceClient client, ProcessedEventStore processedEvents,
                                    MeterRegistry registry) {
        this.client = client;
        this.processedEvents = processedEvents;
        this.registry = registry;
    }

    @RabbitListener(queues = RabbitMQConfig.RESOURCE_EVENTS_QUEUE)
    public void handle(ResourceLowEvent event) {
        String eventId = event.getEventId();
        String resource = event.getResource().name().toLowerCase();
        log.info("Received {} low event (eventId={}, level={})", event.getResource(), eventId, event.getCurrentLevel());

        if (eventId != null && processedEvents.isProcessed(eventId)) {
            log.info("Skipping duplicate event {}", eventId);
            registry.counter("resupply_duplicate_events_total", "resource", resource).increment();
            return;
        }
        if (eventId == null) {
            log.warn("Event has no eventId; processing without deduplication");
        }

        try {
            MachineStatus updated;
            switch (event.getResource()) {
                case TONER -> {
                    updated = client.refillToner();
                    log.info("Toner refilled. New level: {}", updated.getTonerLevel());
                }
                case PAPER -> {
                    updated = client.refillPaper();
                    log.info("Paper refilled. New level: {}", updated.getPaperLevel());
                }
                default -> throw new IllegalStateException("Unexpected resource: " + event.getResource());
            }
            if (eventId != null) {
                processedEvents.markProcessed(eventId);
            }
            registry.counter("resupply_refills_total", "resource", resource, "outcome", "success").increment();
        } catch (RestClientException e) {
            log.warn("Refill attempt for {} failed (eventId={}): {}", event.getResource(), eventId, e.getMessage());
            registry.counter("resupply_refills_total", "resource", resource, "outcome", "failed").increment();
            // Rethrow so the listener container retries with backoff and, once
            // attempts are exhausted, dead-letters the message instead of losing it.
            throw e;
        }
    }
}
