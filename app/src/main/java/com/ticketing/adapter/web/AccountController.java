package com.ticketing.adapter.web;

import com.ticketing.core.domain.Reply;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class AccountController {
    public record Registration(String username, String password) {}
    private final JdbcTemplate sql;
    private final PasswordEncoder passwords;
    private final PurchaseScope scope;

    public AccountController(JdbcTemplate sql, PasswordEncoder passwords, PurchaseScope scope) {
        this.sql = sql;
        this.passwords = passwords;
        this.scope = scope;
    }

    private record Membership(UUID site, UUID account, String role, String templateKey, OffsetDateTime joinedAt) {}

    @Transactional(readOnly=true)
    @GetMapping("/api/sites/{slug}/me")
    public ResponseEntity<?> profile(@PathVariable String slug, Principal principal) {
        // Existing tickets remain accessible when new sales have been suspended.
        Membership member = member(slug, principal);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
            "username", principal.getName(), "role", member.role(), "templateKey", member.templateKey(),
            "joinedAt", member.joinedAt(),
            "orders", purchases(member)));
    }

    private Membership member(String slug, Principal principal) {
        return sql.query("""
            SELECT s.id AS site, s.template_key, a.id AS account,
                   CASE WHEN m.account_id IS NULL THEN 'BUYER' ELSE 'ADMIN' END AS role,
                   CASE WHEN m.account_id IS NULL THEN c.joined_at ELSE a.created_at END AS joined_at
            FROM site s JOIN app_account a ON a.username=?
            LEFT JOIN site_customer c ON c.site_id=s.id AND c.account_id=a.id
            LEFT JOIN site_membership m ON m.site_id=s.id AND m.account_id=a.id
            WHERE s.slug=? AND (c.account_id IS NOT NULL OR m.account_id IS NOT NULL)
            """, (r,n) -> new Membership(r.getObject("site", UUID.class), r.getObject("account", UUID.class),
                r.getString("role"), r.getString("template_key"), r.getObject("joined_at", OffsetDateTime.class)), principal.getName(), slug)
            .stream().findFirst().orElseThrow(SiteAccess::missing);
    }

    private static final String CATALOG_JOINS = """
            JOIN sale_item i ON i.id=h.sale_item_id JOIN sales_event e ON e.id=i.event_id
            JOIN site shop ON shop.id=e.site_id
            LEFT JOIN product_photo p ON p.item_id=i.id AND i.status='ACTIVE' AND shop.publication_state='PUBLISHED'
            LEFT JOIN screening s ON s.event_id=e.id AND s.site_id=e.site_id
            LEFT JOIN screening_seat ss ON ss.screening_id=s.id AND ss.sale_item_id=i.id
            LEFT JOIN movie m ON m.site_id=s.site_id AND m.slug=s.movie_slug
            LEFT JOIN movie_poster poster ON poster.site_id=m.site_id AND poster.movie_slug=m.slug
                AND NOT m.archived AND shop.publication_state='PUBLISHED'
            """;

    @Transactional(readOnly=true)
    @GetMapping("/api/sites/{slug}/holds")
    public ResponseEntity<?> activeHolds(@PathVariable String slug, Principal principal) {
        Membership member = member(slug, principal);
        var holds = CatalogImages.links(member.site(), sql.queryForList("""
            SELECT h.id AS "holdId", h.expires_at AS "expiresAt", h.quantity,
                   h.unit_price_snapshot * h.quantity AS amount, e.title AS "eventTitle",
                   COALESCE(s.movie_title,h.item_name_snapshot) AS title,
                   p.photo_id AS "photoId", poster.poster_id AS "posterId",
                   s.starts_at AS "startsAt", s.auditorium, ss.seat_code AS "seatCode", m.artwork
            FROM hold h
            """ + CATALOG_JOINS + """
            WHERE h.user_id=? AND e.site_id=? AND h.status='ACTIVE' AND h.expires_at > statement_timestamp()
            ORDER BY h.expires_at, h.id
            """, member.account(), member.site()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
            "username", principal.getName(), "templateKey", member.templateKey(), "holds", holds));
    }

    private List<Map<String,Object>> purchases(Membership member) {
        return CatalogImages.links(member.site(), sql.queryForList("""
            SELECT o.id AS "orderId", COALESCE(s.movie_title,h.item_name_snapshot) AS title,
                   p.photo_id AS "photoId",poster.poster_id AS "posterId",
                   h.quantity, h.unit_price_snapshot AS "unitPrice", o.amount, o.status,
                   o.payment_method AS "paymentMethod", o.ordered_at AS "orderedAt", o.paid_at AS "paidAt",
                   CASE WHEN f.order_id IS NOT NULL THEN 'ISSUED' WHEN x.status='FAILED' THEN 'FAILED'
                        WHEN o.status='PAID' THEN 'PENDING' ELSE 'NONE' END AS "fulfillmentStatus",
                   f.kind, f.code, f.issued_at AS "issuedAt",
                   s.starts_at AS "startsAt", s.auditorium, ss.seat_code AS "seatCode", m.artwork
            FROM orders o JOIN hold h ON h.id=o.hold_id
            LEFT JOIN outbox_event x ON x.order_id=o.id AND x.type='OrderConfirmed'
            LEFT JOIN fulfillment f ON f.order_id=o.id
            """ + CATALOG_JOINS + """
            WHERE o.user_id=? AND e.site_id=?
            ORDER BY COALESCE(o.paid_at,o.ordered_at,f.issued_at) DESC NULLS LAST, h.expires_at DESC, o.id
            """, member.account(), member.site()));
    }

    @Transactional
    @PostMapping({"/api/accounts", "/api/sites/{slug}/accounts"})
    public ResponseEntity<?> register(@PathVariable(required=false) String slug, @RequestBody Registration input) {
        UUID site = scope.publishedSite(slug == null ? "cinema" : slug);
        if (input.username() == null || !input.username().matches("[a-z][a-z0-9_]{2,31}") ||
            input.password() == null || input.password().isBlank() || input.password().length() < 8 ||
            input.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            return SalesController.response(Reply.error(400, "INVALID_ACCOUNT",
                "아이디는 소문자로 시작하는 영문 소문자·숫자·밑줄 3~32자, 비밀번호는 8자 이상 72바이트 이하로 입력하세요."));
        }
        UUID id = UUID.nameUUIDFromBytes(input.username().getBytes(StandardCharsets.UTF_8));
        int inserted = sql.update("""
            INSERT INTO app_account(id,username,password_hash,role) VALUES (?,?,?,'BUYER')
            ON CONFLICT DO NOTHING
            """, id, input.username(), passwords.encode(input.password()));
        if (inserted == 0) return SalesController.response(Reply.error(409, "USERNAME_TAKEN", "이미 사용 중인 아이디입니다."));
        scope.addCustomer(site, id);
        return ResponseEntity.status(201).body(Map.of("username", input.username()));
    }
}
