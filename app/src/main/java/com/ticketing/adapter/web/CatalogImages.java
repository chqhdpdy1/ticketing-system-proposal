package com.ticketing.adapter.web;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CatalogImages {
    private static final String PRODUCT = "/api/product-images/";
    private static final String POSTER = "/api/movie-posters/";
    private static final String OPERATOR = """
        OR EXISTS (SELECT 1 FROM site_membership sm JOIN app_account a ON a.id=sm.account_id
                   WHERE sm.site_id=s.id AND a.username=?))
        """;
    private final JdbcTemplate sql;

    public CatalogImages(JdbcTemplate sql) { this.sql = sql; }

    static Map<String,Object> link(UUID site, Map<String,Object> row) {
        var view = new LinkedHashMap<>(row);
        if (view.containsKey("photoId")) {
            Object id = view.remove("photoId");
            view.put("imageUrl", id == null ? null : PRODUCT + site + "/" + id);
        }
        if (view.containsKey("posterId")) {
            Object id = view.remove("posterId");
            view.put("posterUrl", id == null ? null : POSTER + site + "/" + id);
        }
        return view;
    }

    static List<Map<String,Object>> links(UUID site, List<Map<String,Object>> rows) {
        return rows.stream().map(row -> link(site, row)).toList();
    }

    @GetMapping(PRODUCT + "{siteId}/{photoId}")
    public ResponseEntity<byte[]> product(@PathVariable UUID siteId, @PathVariable UUID photoId, Principal user) {
        return read(siteId, photoId, user, """
            SELECT p.content_type,p.image_bytes FROM product_photo p
            JOIN sale_item i ON i.id=p.item_id JOIN sales_event e ON e.id=i.event_id
            JOIN site s ON s.id=e.site_id
            WHERE s.id=? AND p.photo_id=? AND e.domain_key='goods' AND i.status<>'REMOVED'
              AND ((s.publication_state='PUBLISHED' AND i.status='ACTIVE')
            """ + OPERATOR);
    }

    @GetMapping(POSTER + "{siteId}/{posterId}")
    public ResponseEntity<byte[]> poster(@PathVariable UUID siteId, @PathVariable UUID posterId, Principal user) {
        return read(siteId, posterId, user, """
            SELECT p.content_type,p.image_bytes FROM movie_poster p
            JOIN movie m ON m.site_id=p.site_id AND m.slug=p.movie_slug
            JOIN site s ON s.id=m.site_id
            WHERE s.id=? AND p.poster_id=? AND s.template_key='cinema'
              AND ((s.publication_state='PUBLISHED' AND NOT m.archived)
            """ + OPERATOR);
    }

    private ResponseEntity<byte[]> read(UUID site, UUID id, Principal user, String query) {
        // A URL alone conveys no preview rights. Recheck publication and membership on every read.
        CatalogImage photo = sql.query(query, (r,n) -> new CatalogImage(r.getString(1),r.getBytes(2)),
            site, id, user == null ? null : user.getName())
            .stream().findFirst().orElseThrow(SiteAccess::missing);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(photo.type())).body(photo.bytes());
    }
}
