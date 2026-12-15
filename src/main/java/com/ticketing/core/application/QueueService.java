package com.ticketing.core.application;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.Lease;
import com.ticketing.core.domain.Sales.SalesEvent;
import com.ticketing.core.port.QueuePort;
import com.ticketing.core.port.SalesStorePort;

import java.util.LinkedHashMap;
import java.util.UUID;

public final class QueueService {
    private final SalesStorePort store;
    private final QueuePort queue;

    public QueueService(SalesStorePort store, QueuePort queue) {
        this.store = store;
        this.queue = queue;
    }

    public Reply access(UUID eventId, UUID user, boolean join) {
        SalesEvent event = store.event(eventId);
        if (event == null) return Reply.missing();
        if (!event.isOpen(store.now())) return Reply.conflict("EVENT_CLOSED");
        Lease lease = join ? queue.join(eventId, event.queueEpoch(), user) : queue.status(eventId, event.queueEpoch(), user);
        var body = new LinkedHashMap<String, Object>();
        body.put("position", lease.position());
        body.put("status", lease.status());
        body.put("leaseToken", lease.leaseToken());
        body.put("expiresAt", lease.expiresAt());
        return Reply.of(200, body);
    }

    public void tick() {
        for (SalesEvent event : store.openEvents()) {
            try {
                queue.admit(event.id(), event.queueEpoch());
            } catch (QueuePort.Unavailable failure) {
                // A reachable Redis with no marker signifies a fresh namespace.
                if (failure.getCause() != null) continue;
                store.incrementEpoch(event.id());
                try {
                    queue.initialize(event.id(), store.event(event.id()).queueEpoch());
                } catch (QueuePort.Unavailable ignored) {
                    // A later tick will initialize a new epoch after connectivity returns.
                }
            }
        }
    }
}
