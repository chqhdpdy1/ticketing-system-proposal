package com.ticketing.core.port;

import com.ticketing.core.domain.Sales.Inventory;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ManagedInventoryPort {
    record Product(Inventory inventory, long stockVersion, boolean removed, int maximumTotal, int maxPerOrder,
                   Map<String, Object> view) {}

    List<Map<String, Object>> products(UUID site, UUID event, String status);
    Product product(UUID site, UUID item, boolean lock);
    Map<String, Object> saveAdjustment(UUID site, String actor, Product before, Inventory after, String reason);
}
