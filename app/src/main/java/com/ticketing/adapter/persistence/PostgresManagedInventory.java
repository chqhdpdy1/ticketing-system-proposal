package com.ticketing.adapter.persistence;

import com.ticketing.core.domain.Sales.Inventory;
import com.ticketing.core.port.ManagedInventoryPort;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PostgresManagedInventory implements ManagedInventoryPort {
    private static final String ROW = """
        SELECT s.id,s.external_ref AS "externalRef",s.name,s.description,s.unit_price AS "unitPrice",
               s.max_per_order AS "maxPerOrder",s.status,s.version,i.total_qty AS "totalQty",
               i.held_qty AS "heldQty",i.sold_qty AS "soldQty",i.version AS "inventoryVersion",
               (i.total_qty-i.held_qty-i.sold_qty) AS "availableQty",e.domain_key AS "domainKey",
               p.photo_id AS "photoId"
        FROM sale_item s JOIN sales_event e ON e.id=s.event_id JOIN inventory i ON i.sale_item_id=s.id
        LEFT JOIN product_photo p ON p.item_id=s.id
        WHERE e.site_id=?
        """;
    private final JdbcTemplate sql;
    private final PostgresSalesAdapter sales;

    public PostgresManagedInventory(JdbcTemplate sql, PostgresSalesAdapter sales) {
        this.sql = sql;
        this.sales = sales;
    }

    @Override public List<Map<String, Object>> products(UUID site, UUID event, String status) {
        if (status == null) return sql.queryForList(ROW + " AND e.id=? ORDER BY s.external_ref", site, event);
        return sql.queryForList(ROW + " AND e.id=? AND s.status=? ORDER BY s.external_ref", site, event, status);
    }

    @Override public Product product(UUID site, UUID item, boolean lock) {
        String query = ROW + " AND s.id=?" + (lock ? " FOR UPDATE OF s,i" : "");
        return sql.queryForList(query, site, item).stream().findFirst().map(row -> {
            var stock = new Inventory(item, (int)row.get("totalQty"), (int)row.get("heldQty"), (int)row.get("soldQty"));
            int maximum = "cinema".equals(row.get("domainKey")) ? 1 : Integer.MAX_VALUE;
            return new Product(stock, (long)row.get("inventoryVersion"), "REMOVED".equals(row.get("status")),
                maximum, (int)row.get("maxPerOrder"), row);
        }).orElse(null);
    }

    @Override public Map<String, Object> saveAdjustment(UUID site, String actor, Product before, Inventory after, String reason) {
        UUID item = after.itemId();
        sql.update("UPDATE inventory SET total_qty=?,version=version+1 WHERE sale_item_id=?", after.totalQty(), item);
        var updated = product(site, item, false).view();
        sql.update("INSERT INTO admin_audit(site_id,actor,action,target_id,details) VALUES (?,?,'INVENTORY_ADJUST',?,?)",
            site, actor, item, sales.encode(Map.of("before", before.view(), "after", updated, "reason", reason)));
        return updated;
    }
}
