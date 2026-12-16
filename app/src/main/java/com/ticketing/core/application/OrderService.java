package com.ticketing.core.application;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.*;
import com.ticketing.core.port.PaymentPort;
import com.ticketing.core.port.SalesStorePort;

import java.util.Map;
import java.util.UUID;

public final class OrderService {
    private final SalesStorePort store;
    private final PaymentPort payment;

    public OrderService(SalesStorePort store, PaymentPort payment) {
        this.store = store;
        this.payment = payment;
    }

    public Reply create(UUID user, UUID holdId, String key) {
        return create(user,holdId,key,null);
    }

    public Reply create(UUID user, UUID holdId, String key, String site) {
        if (holdId == null || !HoldService.validKey(key)) return Reply.invalid();
        return store.transaction(() -> store.once(user, HoldService.operation(site,"order"), key, holdId.toString(), () -> {
            Hold reference = store.hold(holdId, false);
            if (reference == null || !reference.userId().equals(user)) return Reply.missing();
            Inventory inventory = store.lockInventory(reference.itemId());
            Hold hold = store.hold(holdId, true);
            Order existing = store.orderByHold(holdId, true);
            expireIfDue(inventory, hold, existing);
            if (existing != null) return orderReply(200, store.order(existing.id()));
            if (hold.status() != HoldStatus.ACTIVE || hold.expiredAt(store.now())) return Reply.conflict("HOLD_INACTIVE");
            Order order = new Order(UUID.randomUUID(), holdId, user, hold.amount(), OrderStatus.PENDING);
            store.insert(order);
            return orderReply(201, order);
        }));
    }

    public Reply pay(UUID user, UUID id, Payment selection, String key) {
        return pay(user,id,selection,key,null);
    }

    public Reply pay(UUID user, UUID id, Payment selection, String key, String site) {
        return pay(user, id, selection, null, key, site);
    }

    public Reply pay(UUID user, UUID id, Payment selection, PaymentMethod method, String key, String site) {
        if (selection == null || !HoldService.validKey(key)) return Reply.invalid();
        // Preserve the fingerprint of legacy demo clients that omit the method.
        String hash = id + "/" + selection + (method == null ? "" : "/" + method);
        return store.transaction(() -> store.once(user, HoldService.operation(site,"pay"), key, hash, () -> {
            Order reference = store.order(id);
            if (reference == null || !reference.userId().equals(user)) return Reply.missing();
            Hold initial = store.hold(reference.holdId(), false);
            Inventory inventory = store.lockInventory(initial.itemId());
            Hold hold = store.hold(initial.id(), true);
            Order order = store.orderByHold(hold.id(), true);
            if (order.status() != OrderStatus.PENDING) return paymentReply(order);
            if (expireIfDue(inventory, hold, order)) return Reply.conflict("HOLD_EXPIRED");
            if (hold.status() != HoldStatus.ACTIVE) return Reply.conflict("HOLD_INACTIVE");
            Payment result = payment.decide(new PaymentPort.Request(order.id(), order.amount(), method, selection));
            boolean approved = result == Payment.APPROVED;
            HoldService.end(store, inventory, hold, order, approved ? HoldStatus.CONFIRMED : HoldStatus.RELEASED,
                            approved ? OrderStatus.PAID : OrderStatus.FAILED, new PaymentDecision(result, method));
            if (approved) {
                SaleItem item = store.item(hold.itemId());
                SalesEvent event = store.event(item.eventId());
                store.append(new OrderConfirmed(event.id(), id, user, event.domainKey(), item.externalRef(),
                                                hold.quantity(), order.amount()));
            }
            return paymentReply(store.order(id));
        }));
    }

    public Reply find(UUID user, UUID id) {
        Order order = store.order(id);
        if (order == null || !order.userId().equals(user)) return Reply.missing();
        return Reply.of(200, Map.of("orderId", id, "status", order.status(), "amount", order.amount(),
                                    "expiresAt", store.hold(order.holdId(), false).expiresAt(),
                                    "fulfillmentStatus", store.fulfillmentStatus(id)));
    }

    private boolean expireIfDue(Inventory inventory, Hold hold, Order order) {
        if (hold.status() != HoldStatus.ACTIVE || !hold.expiredAt(store.now())) return false;
        HoldService.end(store, inventory, hold, order, HoldStatus.EXPIRED, OrderStatus.EXPIRED, null);
        return true;
    }

    private Reply paymentReply(Order order) {
        return Reply.of(200, Map.of("orderId", order.id(), "status", order.status(),
                                    "fulfillmentStatus", store.fulfillmentStatus(order.id())));
    }

    private Reply orderReply(int code, Order order) {
        return Reply.of(code, Map.of("orderId", order.id(), "status", order.status(), "amount", order.amount()));
    }
}
