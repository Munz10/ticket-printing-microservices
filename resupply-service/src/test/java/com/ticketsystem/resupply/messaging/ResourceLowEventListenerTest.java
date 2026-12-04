package com.ticketsystem.resupply.messaging;

import com.ticketsystem.resupply.idempotency.ProcessedEventStore;
import com.ticketsystem.resupply.model.MachineStatus;
import com.ticketsystem.resupply.service.PrintingServiceClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class ResourceLowEventListenerTest {

    private SimpleMeterRegistry registry;
    private ProcessedEventStore store;
    private PrintingServiceClient client;
    private ResourceLowEventListener listener;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        store = new ProcessedEventStore(100);
        client = mock(PrintingServiceClient.class);
        listener = new ResourceLowEventListener(client, store, registry);
    }

    private static ResourceLowEvent event(String id, ResourceLowEvent.Resource resource) {
        return new ResourceLowEvent(id, resource, 0, Instant.now());
    }

    @Test
    void refillsTonerWhenTonerLowEventReceived() {
        when(client.refillToner()).thenReturn(new MachineStatus());

        listener.handle(event("e-1", ResourceLowEvent.Resource.TONER));

        verify(client, times(1)).refillToner();
        verify(client, never()).refillPaper();
        assertEquals(1.0, registry.counter("resupply_refills_total", "resource", "toner", "outcome", "success").count());
    }

    @Test
    void refillsPaperWhenPaperLowEventReceived() {
        when(client.refillPaper()).thenReturn(new MachineStatus());

        listener.handle(event("e-2", ResourceLowEvent.Resource.PAPER));

        verify(client, times(1)).refillPaper();
        verify(client, never()).refillToner();
        assertEquals(1.0, registry.counter("resupply_refills_total", "resource", "paper", "outcome", "success").count());
    }

    @Test
    void skipsDuplicateEventWithSameEventId() {
        when(client.refillToner()).thenReturn(new MachineStatus());

        listener.handle(event("dup-1", ResourceLowEvent.Resource.TONER));
        listener.handle(event("dup-1", ResourceLowEvent.Resource.TONER));

        verify(client, times(1)).refillToner();
        assertEquals(1.0, registry.counter("resupply_duplicate_events_total", "resource", "toner").count());
    }

    @Test
    void processesDistinctEventsIndependently() {
        when(client.refillToner()).thenReturn(new MachineStatus());

        listener.handle(event("a", ResourceLowEvent.Resource.TONER));
        listener.handle(event("b", ResourceLowEvent.Resource.TONER));

        verify(client, times(2)).refillToner();
    }

    @Test
    void rethrowsAndDoesNotMarkEventProcessedWhenRefillFails() {
        when(client.refillToner()).thenThrow(new ResourceAccessException("connection refused"));

        // Rethrown so the container can retry with backoff and then dead-letter
        assertThrows(ResourceAccessException.class,
                () -> listener.handle(event("fail-1", ResourceLowEvent.Resource.TONER)));

        assertFalse(store.isProcessed("fail-1"));
        assertEquals(1.0, registry.counter("resupply_refills_total", "resource", "toner", "outcome", "failed").count());
    }

    @Test
    void storeEvictsOldestKeysBeyondCapacity() {
        ProcessedEventStore small = new ProcessedEventStore(2);
        small.markProcessed("1");
        small.markProcessed("2");
        small.markProcessed("3");

        assertFalse(small.isProcessed("1"));
        assertTrue(small.isProcessed("3"));
        assertEquals(2, small.size());
    }
}
