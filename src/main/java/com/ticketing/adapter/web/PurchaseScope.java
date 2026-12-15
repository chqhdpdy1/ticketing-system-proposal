package com.ticketing.adapter.web;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class PurchaseScope {
    private final JdbcTemplate sql;

    PurchaseScope(JdbcTemplate sql) { this.sql = sql; }

    UUID publishedSite(String slug) {
        return sql.queryForList("""
            SELECT id FROM site WHERE slug=? AND publication_state='PUBLISHED' FOR SHARE
            """, UUID.class, slug).stream().findFirst().orElseThrow(SiteAccess::missing);
    }

    UUID saleSite(String slug, UUID eventId) {
        return sql.queryForList("""
            SELECT s.id FROM site s JOIN sales_event e ON e.site_id=s.id
            WHERE s.slug=? AND s.publication_state='PUBLISHED' AND e.id=? FOR SHARE OF s
            """, UUID.class, slug, eventId).stream().findFirst().orElseThrow(SiteAccess::missing);
    }

    void addCustomer(UUID site, UUID account) {
        sql.update("INSERT INTO site_customer(site_id,account_id) VALUES (?,?) ON CONFLICT DO NOTHING", site, account);
    }

    boolean ownsHold(String slug, UUID id, UUID user) { return owns(slug, id, user, false); }
    boolean ownsOrder(String slug, UUID id, UUID user) { return owns(slug, id, user, true); }

    private boolean owns(String slug, UUID id, UUID user, boolean order) {
        if (id == null) return false;
        String resource = order ? " JOIN orders o ON o.hold_id=h.id WHERE o.id=? AND o.user_id=?"
            : " WHERE h.id=? AND h.user_id=?";
        String query = """
            SELECT EXISTS(SELECT 1 FROM hold h JOIN sale_item i ON i.id=h.sale_item_id
                JOIN sales_event e ON e.id=i.event_id JOIN site s ON s.id=e.site_id
            """ + resource;
        if (slug == null)
            return Boolean.TRUE.equals(sql.queryForObject(query + " AND s.slug IN ('cinema','goods'))", Boolean.class, id, user));
        return Boolean.TRUE.equals(sql.queryForObject(query + " AND s.slug=?)", Boolean.class, id, user, slug));
    }
}
