package com.ticketing.core.port;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

public interface SalesStorePort {
    <T> T transaction(Supplier<T> work);
    Instant now();
    List<SalesEvent> events();
    List<SalesEvent> openEvents();
    SalesEvent event(UUID id);
    List<Map<String, Object>> items(UUID eventId);
    UUID register(EventInput event);
    SaleItem item(UUID id);
    boolean allowNewHold(UUID userId, UUID eventId);
    SaleItem lockActiveItem(UUID eventId, UUID id);
    Inventory lockInventory(UUID id);
    void save(Inventory inventory);
    Hold hold(UUID id, boolean lock);
    void insert(Hold hold);
    void updateHold(UUID id, HoldStatus status);
    List<UUID> expired();
    Order order(UUID id);
    Order orderByHold(UUID id, boolean lock);
    void insert(Order order);
    void updateOrder(UUID id, OrderStatus status, PaymentDecision payment);
    Reply replay(UUID user, String operation, String key, String hash);
    Reply once(UUID user, String operation, String key, String hash, Supplier<Reply> work);
    void append(OrderConfirmed event);
    String fulfillmentStatus(UUID orderId);
    Fulfillment fulfillment(UUID orderId);
    void incrementEpoch(UUID eventId);
}
