package com.ticketing.core.application;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.OrderStatus;
import com.ticketing.core.port.SalesStorePort;
import java.util.Map;
import java.util.UUID;

public final class FulfillmentQueryService {
    private final SalesStorePort store;

    public FulfillmentQueryService(SalesStorePort store) { this.store = store; }

    public Reply find(UUID user, UUID id) {
        var order = store.order(id);
        if (order == null || !order.userId().equals(user)) return Reply.missing();
        if (order.status() != OrderStatus.PAID) return Reply.conflict("ORDER_NOT_PAID");
        var result = store.fulfillment(id);
        if (result != null) return Reply.of(200, Map.of("kind", result.kind(), "code", result.code(), "payload", result.payload()));
        String status = store.fulfillmentStatus(id);
        if (status.equals("FAILED")) return Reply.conflict("FULFILLMENT_FAILED");
        return Reply.of(202, Map.of("status", "PENDING"));
    }
}
