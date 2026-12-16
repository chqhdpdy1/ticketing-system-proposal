package com.ticketing.core.application;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.port.ManagedInventoryPort;
import com.ticketing.core.port.SalesStorePort;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

public final class InventoryService {
    private final SalesStorePort sales;
    private final ManagedInventoryPort products;

    public InventoryService(SalesStorePort sales, ManagedInventoryPort products) {
        this.sales = sales;
        this.products = products;
    }

    public Reply adjust(UUID site, UUID item, String actor, Long version, Integer total, String reason,
                        String key, String requestFingerprint) {
        if (total == null || total < 0 || reason == null || reason.isBlank() || reason.length() > 500
                || !HoldService.validKey(key)) return Reply.invalid();
        UUID user = UUID.nameUUIDFromBytes(actor.getBytes(StandardCharsets.UTF_8));
        return sales.transaction(() -> sales.once(user, "admin/" + site + "/stock", key, requestFingerprint, () -> {
            var product = products.product(site, item, true);
            if (product == null) return Reply.missing();
            if (version == null || version < 0) return Reply.invalid();
            if (product.removed()) return Reply.error(409, "PRODUCT_REMOVED", "제거된 상품입니다.");
            if (product.stockVersion() != version)
                return Reply.error(409, "STALE_VERSION", "다른 변경이 저장되었습니다. 최신 값으로 다시 확인하세요.");
            var stock = product.inventory();
            int minimum = stock.committedQty();
            if (total < minimum) return Reply.of(409, Map.of("code", "INVENTORY_BELOW_COMMITTED",
                "message", "선점·판매 수량을 포함한 최소 총량은 " + minimum + "입니다.", "minimumTotal", minimum));
            if (total > product.maximumTotal() || product.maxPerOrder() > product.maximumTotal()) return Reply.invalid();
            return Reply.of(200, products.saveAdjustment(site, actor, product, stock.resize(total), reason.strip()));
        }));
    }
}
