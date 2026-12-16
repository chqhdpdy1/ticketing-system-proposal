package com.ticketing.adapter.web;

import com.ticketing.core.domain.Reply;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/sites/{siteId}/customers")
public class CustomerController {
    public record CustomerStatus(Boolean suspended) {}
    private final JdbcTemplate sql;
    private final SiteAccess sites;

    public CustomerController(JdbcTemplate sql, SiteAccess sites) {
        this.sql = sql;
        this.sites = sites;
    }

    @GetMapping
    public Object customers(@PathVariable UUID siteId) {
        sites.require(siteId);
        return sql.queryForList("""
            SELECT a.id,a.username,c.suspended,c.joined_at AS "joinedAt"
            FROM site_customer c JOIN app_account a ON a.id=c.account_id
            WHERE c.site_id=? AND a.role='BUYER' ORDER BY c.joined_at DESC,a.username
            """, siteId);
    }

    @Transactional
    @PatchMapping("/{customerId}")
    public ResponseEntity<?> setStatus(@PathVariable UUID siteId, @PathVariable UUID customerId,
                                       @RequestBody CustomerStatus input) {
        sites.require(siteId);
        if (input.suspended() == null) return SalesController.response(Reply.invalid());
        var current = sql.query("""
            SELECT c.suspended FROM site_customer c JOIN app_account a ON a.id=c.account_id
            WHERE c.site_id=? AND c.account_id=? AND a.role='BUYER' FOR UPDATE OF c
            """, (r,n) -> r.getBoolean(1), siteId, customerId);
        if (current.isEmpty()) return SalesController.response(Reply.missing());
        if (!current.get(0).equals(input.suspended())) {
            sql.update("UPDATE site_customer SET suspended=? WHERE site_id=? AND account_id=?",
                       input.suspended(), siteId, customerId);
            sites.audit(siteId, input.suspended() ? "CUSTOMER_SUSPENDED" : "CUSTOMER_REACTIVATED",
                        customerId, "사이트 신규 구매 권한 변경");
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{customerId}/orders")
    public ResponseEntity<?> orders(@PathVariable UUID siteId, @PathVariable UUID customerId) {
        sites.require(siteId);
        boolean exists = Boolean.TRUE.equals(sql.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM site_customer c JOIN app_account a ON a.id=c.account_id
            WHERE c.site_id=? AND c.account_id=? AND a.role='BUYER')
            """, Boolean.class, siteId, customerId));
        if (!exists) return SalesController.response(Reply.missing());
        return ResponseEntity.ok(sql.queryForList("""
            SELECT o.id,o.amount,o.status,e.title,h.item_name_snapshot AS name,h.quantity FROM orders o
            JOIN hold h ON h.id=o.hold_id JOIN sale_item i ON i.id=h.sale_item_id
            JOIN sales_event e ON e.id=i.event_id WHERE o.user_id=? AND e.site_id=?
            ORDER BY h.expires_at DESC,o.id
            """, customerId, siteId));
    }
}
