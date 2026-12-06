package com.ticketsystem.resupply.idempotency;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Remembers the idempotency keys (eventIds) of events that have already
 * been handled, so a redelivered or duplicated event does not trigger a
 * second refill.
 *
 * Bounded and in-memory on purpose: low-resource events are rare and
 * duplicates arrive close together (broker redelivery, publisher retry),
 * so a window of the most recent N keys is enough. The trade-off is that
 * the window is lost on restart; a shared store (Redis SET NX with a TTL,
 * or a unique-key table) is the next step if the service is scaled out.
 */
@Component
public class ProcessedEventStore {

    private final Set<String> processed;

    public ProcessedEventStore(@Value("${resupply.idempotency.max-tracked-events:10000}") int maxTrackedEvents) {
        this.processed = Collections.synchronizedSet(Collections.newSetFromMap(
                new LinkedHashMap<String, Boolean>() {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                        return size() > maxTrackedEvents;
                    }
                }));
    }

    public boolean isProcessed(String eventId) {
        return processed.contains(eventId);
    }

    /**
     * Records the key once the event's side effect has succeeded. Marking
     * only after success means a failed attempt can still be retried.
     */
    public void markProcessed(String eventId) {
        processed.add(eventId);
    }

    public int size() {
        return processed.size();
    }
}
