package com.ticketing.core.application;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.EventInput;
import com.ticketing.core.domain.Sales.SalesEvent;
import com.ticketing.core.port.SalesStorePort;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class CatalogService {
    private final SalesStorePort store;
    private final Set<String> domains;

    public CatalogService(SalesStorePort store, Set<String> domains) {
        this.store = store;
        this.domains = Set.copyOf(domains);
    }

    public List<SalesEvent> events() { return store.events(); }

    public Reply items(UUID event) {
        if (store.event(event) == null) return Reply.missing();
        return Reply.of(200, Map.of("items", store.items(event)));
    }

    public Reply register(EventInput event) {
        if (event.domainKey() == null || !domains.contains(event.domainKey()) || !validText(event.title()) ||
            event.openAt() == null || event.closeAt() == null || !event.openAt().isBefore(event.closeAt()) ||
            event.items() == null || event.items().isEmpty() || event.items().size() > 1000) return Reply.invalid();
        var refs = new HashSet<String>();
        for (var item : event.items()) {
            if (item == null || !validText(item.externalRef()) || !refs.add(item.externalRef()) || !validText(item.name()) ||
                item.unitPrice() == null || item.unitPrice() < 0 || item.totalQty() == null || item.totalQty() < 0 ||
                item.maxPerOrder() == null || item.maxPerOrder() < 1 ||
                item.unitPrice() > Long.MAX_VALUE / item.maxPerOrder()) return Reply.invalid();
        }
        return store.transaction(() -> event.openAt().isAfter(store.now())
            ? Reply.of(201, Map.of("eventId", store.register(event)))
            : Reply.conflict("EVENT_ALREADY_OPEN"));
    }

    private static boolean validText(String text) {
        return text != null && !text.isBlank() && text.length() <= 160;
    }
}
