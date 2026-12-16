package com.ticketing.core.application;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.*;
import com.ticketing.core.port.QueuePort;
import com.ticketing.core.port.SalesStorePort;

import java.util.Map;
import java.util.UUID;

public final class HoldService {
    private final SalesStorePort store;
    private final QueuePort queue;
    private final int holdSeconds;

    public HoldService(SalesStorePort store, QueuePort queue, int holdSeconds) {
        this.store = store;
        this.queue = queue;
        this.holdSeconds = holdSeconds;
    }

    public Reply create(UUID user, UUID eventId, UUID itemId, Integer quantity, String key, String token) {
        return create(user,eventId,itemId,quantity,key,token,null);
    }

    public Reply create(UUID user, UUID eventId, UUID itemId, Integer quantity, String key, String token, String site) {
        if (!validKey(key) || itemId == null || quantity == null || quantity < 1) return Reply.invalid();
        String operation = operation(site,"hold");
        String hash = eventId + "/" + itemId + "/" + quantity;
        Reply replay = store.replay(user, operation, key, hash);
        if (replay != null) return replay;
        SalesEvent event = store.event(eventId);
        if (event == null) return Reply.missing();
        if (!queue.valid(eventId, event.queueEpoch(), user, token)) return Reply.conflict("INVALID_LEASE");
        return store.transaction(() -> {
            if (!store.allowNewHold(user, eventId)) {
                // A concurrent request may have committed this hold before the restriction.
                Reply committed = store.replay(user, operation, key, hash);
                if (committed != null) return committed;
                return Reply.error(403, "CUSTOMER_SUSPENDED", "이 사이트의 신규 구매가 제한되었습니다.");
            }
            return store.once(user, operation, key, hash, () -> reserve(user, eventId, itemId, quantity));
        });
    }

    private Reply reserve(UUID user, UUID eventId, UUID itemId, int quantity) {
        SaleItem item = store.lockActiveItem(eventId,itemId);
        if (item == null) return Reply.missing();
        if (quantity > item.maxPerOrder()) return Reply.invalid();
        Inventory inventory = store.lockInventory(itemId);
        var now = store.now();
        if (!store.event(eventId).isOpen(now)) return Reply.conflict("EVENT_CLOSED");
        if (quantity > inventory.availableQty()) return Reply.conflict("OUT_OF_STOCK");
        Hold hold = new Hold(UUID.randomUUID(), itemId, user, quantity, item.unitPrice(),
                             now.plusSeconds(holdSeconds), HoldStatus.ACTIVE);
        store.save(inventory.reserve(quantity));
        store.insert(hold);
        return Reply.of(201, Map.of("holdId", hold.id(), "status", hold.status(), "quantity", quantity,
                                    "expiresAt", hold.expiresAt(), "amount", hold.amount()));
    }

    public Reply release(UUID user, UUID id) { return finish(user, id, false); }
    public void expire(UUID id) { finish(null, id, true); }

    private Reply finish(UUID user, UUID id, boolean scheduled) {
        return store.transaction(() -> {
            Hold reference = store.hold(id, false);
            if (reference == null || (!scheduled && !reference.userId().equals(user))) return Reply.missing();
            Inventory inventory = store.lockInventory(reference.itemId());
            Hold hold = store.hold(id, true);
            Order order = store.orderByHold(id, true);
            HoldStatus status = hold.status();
            if (status == HoldStatus.CONFIRMED) return Reply.conflict("HOLD_CONFIRMED");
            if (status == HoldStatus.ACTIVE) {
                if (hold.expiredAt(store.now())) {
                    end(store, inventory, hold, order, HoldStatus.EXPIRED, OrderStatus.EXPIRED, null);
                    status = HoldStatus.EXPIRED;
                } else if (!scheduled) {
                    end(store, inventory, hold, order, HoldStatus.RELEASED, OrderStatus.CANCELLED, null);
                    status = HoldStatus.RELEASED;
                }
            }
            return Reply.of(200, Map.of("holdId", id, "status", status));
        });
    }

    static void end(SalesStorePort store, Inventory inventory, Hold hold, Order order,
                    HoldStatus holdStatus, OrderStatus orderStatus, PaymentDecision payment) {
        store.save(inventory.settle(hold.quantity(), holdStatus == HoldStatus.CONFIRMED));
        store.updateHold(hold.id(), holdStatus);
        if (order != null && order.status() == OrderStatus.PENDING) store.updateOrder(order.id(), orderStatus, payment);
    }

    static boolean validKey(String key) { return key != null && !key.isBlank() && key.length() <= 128; }

    static String operation(String site, String name) { return site == null ? name : "site/" + site + "/" + name; }
}
