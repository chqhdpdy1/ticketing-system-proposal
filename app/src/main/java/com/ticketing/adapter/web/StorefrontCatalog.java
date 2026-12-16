package com.ticketing.adapter.web;

import com.ticketing.bootstrap.InstalledSite;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class StorefrontCatalog {
    private static final String LEGACY_SALE = """
        (s.slug IN ('cinema','goods') AND s.publication_state='PUBLISHED')
        """;
    private final JdbcTemplate sql;
    private final InstalledSite installed;

    public StorefrontCatalog(JdbcTemplate sql, InstalledSite installed) {
        this.sql = sql;
        this.installed = installed;
    }

    @GetMapping("/api/storefront/cinema")
    Map<String, Object> cinema() {
        return published("cinema");
    }

    @GetMapping("/api/sites/{slug}/catalog")
    Map<String, Object> published(@PathVariable String slug) {
        Map<String, Object> site = sql.queryForList("""
            SELECT id,slug,published_name AS name,published_description AS description,template_key AS "templateKey"
            FROM site WHERE slug=? AND publication_state='PUBLISHED'
            """, slug).stream().findFirst().orElseThrow(SiteAccess::missing);
        return catalog(site);
    }

    Map<String, Object> preview(UUID siteId) {
        return catalog(sql.queryForMap("""
            SELECT id,slug,name,description,template_key AS "templateKey" FROM site WHERE id=?
            """, siteId));
    }

    @GetMapping("/api/ready")
    Map<String, Object> ready() {
        boolean ready = Boolean.TRUE.equals(sql.queryForObject("SELECT true", Boolean.class));
        return installed.active() ? Map.of("ready", ready, "slug", installed.slug()) : Map.of("ready", ready);
    }

    List<Map<String, Object>> legacyEvents() {
        return sql.queryForList("""
            SELECT e.id,e.domain_key AS "domainKey",e.title,e.open_at AS "openAt",e.close_at AS "closeAt",
                   e.queue_epoch AS "queueEpoch"
            FROM site s JOIN sales_event_window e ON e.site_id=s.id
            WHERE
            """ + LEGACY_SALE + " ORDER BY e.domain_key,e.title,e.id");
    }

    boolean allowsLegacySale(UUID eventId, boolean lock) {
        return sql.queryForList("""
            SELECT
            """ + LEGACY_SALE + " FROM site s JOIN sales_event e ON e.site_id=s.id WHERE e.id=?"
            + (lock ? " FOR SHARE OF s" : ""), Boolean.class, eventId).stream().anyMatch(Boolean.TRUE::equals);
    }

    boolean publishedEvent(String slug, UUID eventId) {
        return Boolean.TRUE.equals(sql.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM site s JOIN sales_event e ON e.site_id=s.id
                          WHERE s.slug=? AND s.publication_state='PUBLISHED' AND e.id=?)
            """, Boolean.class, slug, eventId));
    }

    private Map<String, Object> catalog(Map<String, Object> site) {
        UUID siteId = (UUID)site.get("id");
        if (!"cinema".equals(site.get("templateKey"))) return Map.of(
            "site", site,
            "events", sql.queryForList("""
                SELECT id,title,open_at AS "openAt",close_at AS "closeAt"
                FROM sales_event_window WHERE site_id=? ORDER BY open_at,id
                """, siteId),
            "items", CatalogImages.links(siteId, sql.queryForList("""
                SELECT i.id,i.name,i.description,i.unit_price AS "unitPrice",e.title AS "eventTitle",
                       e.id AS "eventId", i.max_per_order AS "maxPerOrder",p.photo_id AS "photoId",
                       stock.total_qty-stock.held_qty-stock.sold_qty AS "availableQty",
                       e.is_open AS open
                FROM sale_item i JOIN sales_event_window e ON e.id=i.event_id
                JOIN inventory stock ON stock.sale_item_id=i.id
                LEFT JOIN product_photo p ON p.item_id=i.id
                WHERE e.site_id=? AND i.status='ACTIVE' ORDER BY e.open_at,i.name,i.id
                """, siteId)));
        return Map.of(
            "site", site,
            "movies", CatalogImages.links(siteId, sql.queryForList("""
                SELECT m.*,p.poster_id AS "posterId"
                FROM movie m LEFT JOIN movie_poster p ON p.site_id=m.site_id AND p.movie_slug=m.slug
                WHERE m.site_id=? AND NOT m.archived ORDER BY m.popularity,m.slug
                """, siteId)),
            "sessions", sql.queryForList("""
                SELECT s.movie_slug AS slug, s.id AS "eventId", s.auditorium,
                       to_char(s.starts_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD') AS day,
                       to_char(s.starts_at AT TIME ZONE 'Asia/Seoul', 'HH24:MI') AS time,
                       COALESCE(sum(i.total_qty-i.held_qty-i.sold_qty),0) AS available,
                       s.is_open AS open
                FROM sales_event_window s
                JOIN movie m ON m.site_id=s.site_id AND m.slug=s.movie_slug
                LEFT JOIN screening_seat ss ON ss.screening_id=s.screening_id
                LEFT JOIN sale_item item ON item.id=ss.sale_item_id AND item.status='ACTIVE'
                LEFT JOIN inventory i ON i.sale_item_id=item.id
                WHERE NOT m.archived AND s.site_id=?
                GROUP BY s.id,s.movie_slug,s.auditorium,s.starts_at,s.is_open ORDER BY s.starts_at
                """, siteId));
    }

}
