package com.ticketing.core.application;

import com.ticketing.core.port.FulfillmentPort;
import com.ticketing.core.port.FulfillmentStorePort;
import com.ticketing.core.port.OutboxStorePort;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class OutboxDispatcher {
    private final OutboxStorePort outbox;
    private final FulfillmentStorePort results;
    private final Map<String, FulfillmentPort> adapters;

    public OutboxDispatcher(OutboxStorePort outbox, FulfillmentStorePort results, List<FulfillmentPort> adapters) {
        this.outbox = outbox;
        this.results = results;
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(FulfillmentPort::domainKey, Function.identity()));
    }

    public void dispatch() {
        for (int i = 0; i < 20; i++) {
            if (!outbox.dispatchNext(event -> results.save(adapters.get(event.domainKey()).fulfill(event)))) return;
        }
    }
}
