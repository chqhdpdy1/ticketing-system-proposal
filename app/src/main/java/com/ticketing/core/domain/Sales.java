package com.ticketing.core.domain;

import java.time.Instant;
import java.util.UUID;

public final class Sales {
    private Sales() {}

    public enum HoldStatus { ACTIVE, CONFIRMED, EXPIRED, RELEASED }
    public enum OrderStatus { PENDING, PAID, FAILED, EXPIRED, CANCELLED }
    public enum Payment { APPROVED, DECLINED }
    public enum PaymentMethod { CARD, NAVER_PAY, KAKAO_PAY, TOSS_PAY, ALIPAY, BANK_TRANSFER }
    public record PaymentDecision(Payment result, PaymentMethod method) {}

    public record SalesEvent(UUID id, String domainKey, String title, Instant openAt, Instant closeAt, long queueEpoch) {
        public boolean isOpen(Instant now) {
            return !now.isBefore(openAt) && now.isBefore(closeAt);
        }
    }

    public record SaleItem(UUID id, UUID eventId, String externalRef, String name, long unitPrice, int maxPerOrder) {}

    public record Inventory(UUID itemId, int totalQty, int heldQty, int soldQty) {
        public int committedQty() { return Math.addExact(heldQty, soldQty); }
        public int availableQty() { return totalQty - committedQty(); }

        public Inventory resize(int newTotal) {
            if (newTotal < committedQty()) throw new IllegalArgumentException("Stock is already committed");
            return new Inventory(itemId, newTotal, heldQty, soldQty);
        }

        public Inventory reserve(int quantity) {
            if (quantity <= 0 || quantity > availableQty()) throw new IllegalArgumentException("Invalid reservation");
            return new Inventory(itemId, totalQty, heldQty + quantity, soldQty);
        }

        public Inventory settle(int quantity, boolean sold) {
            if (quantity <= 0 || quantity > heldQty) throw new IllegalArgumentException("Invalid settlement");
            return new Inventory(itemId, totalQty, heldQty - quantity, soldQty + (sold ? quantity : 0));
        }
    }

    public record Hold(UUID id, UUID itemId, UUID userId, int quantity, long unitPrice, Instant expiresAt, HoldStatus status) {
        public long amount() { return Math.multiplyExact(unitPrice, quantity); }
        public boolean expiredAt(Instant now) { return !now.isBefore(expiresAt); }
    }

    public record Order(UUID id, UUID holdId, UUID userId, long amount, OrderStatus status) {}
    public record OrderConfirmed(UUID eventId, UUID orderId, UUID userId, String domainKey, String externalRef,
                                 int quantity, long amount) {}
    public record Fulfillment(String kind, String code, OrderConfirmed payload) {}
    public record Lease(Long position, String status, String leaseToken, Instant expiresAt) {}
    public record ItemInput(String externalRef, String name, Long unitPrice, Integer totalQty, Integer maxPerOrder) {}
    public record EventInput(String domainKey, String title, Instant openAt, Instant closeAt, java.util.List<ItemInput> items) {}
}
