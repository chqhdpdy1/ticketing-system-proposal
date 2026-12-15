package com.ticketing.core.port;

import com.ticketing.core.domain.Sales.OrderConfirmed;
import java.util.UUID;
import java.util.function.Consumer;

public interface OutboxStorePort {
    boolean dispatchNext(Consumer<OrderConfirmed> handler);
    boolean retry(UUID id);
}
