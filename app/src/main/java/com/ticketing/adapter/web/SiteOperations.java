package com.ticketing.adapter.web;

import java.util.List;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.ticketing.core.port.OutboxStorePort;

@RestController
@RequestMapping("/api/admin/sites")
public class SiteOperations {
    private final SiteAccess access;
    private final JdbcTemplate sql;
    private final OutboxStorePort outbox;
    private static final String ORDER_SITE = """
        FROM orders o JOIN hold h ON h.id=o.hold_id JOIN sale_item i ON i.id=h.sale_item_id
        JOIN sales_event e ON e.id=i.event_id LEFT JOIN outbox_event x ON x.order_id=o.id
        """;
    private static final String SITE_EVENTS = """
        SELECT id,title,domain_key,open_at,close_at AS sale_end,auditorium,starts_at,queue_epoch,closed,is_open
        FROM sales_event_window WHERE site_id=?
        """;

    public SiteOperations(SiteAccess access, JdbcTemplate sql, OutboxStorePort outbox) {
        this.access = access;
        this.sql = sql;
        this.outbox = outbox;
    }

    @GetMapping
    List<Map<String,Object>> sites() {
        return sql.queryForList("""
            SELECT s.id,s.slug,s.name,s.description,s.version,s.template_key AS "templateKey",
                   s.publication_state AS "publicationState"
            FROM site s JOIN site_membership m ON m.site_id=s.id JOIN app_account a ON a.id=m.account_id
            WHERE a.username=? ORDER BY s.name,s.id
            """, access.actor());
    }

    @GetMapping("/{siteId}/overview")
    Map<String,Object> overview(@PathVariable UUID siteId) {
        access.require(siteId);
        // Count each entity at its own grain. A removed item still owns its past sales.
        return sql.queryForMap("""
            WITH events AS (""" + SITE_EVENTS + """
            ), items AS (
                SELECT i.id,i.status FROM sale_item i JOIN events e ON e.id=i.event_id
            )
            SELECT (SELECT count(*) FROM site_customer c JOIN app_account a ON a.id=c.account_id
                    WHERE c.site_id=? AND a.role='BUYER') AS "customerCount",
                   (SELECT count(*) FROM events) AS "eventCount",
                   (SELECT count(*) FROM events
                    WHERE is_open) AS "activeEventCount",
                   (SELECT count(*) FROM items WHERE status<>'REMOVED') AS "itemCount",
                   (SELECT count(*) FROM items WHERE status='ACTIVE') AS "activeItemCount",
                   count(*) FILTER (WHERE o.status='PAID') AS "paidCount",
                   COALESCE(sum(o.amount) FILTER (WHERE o.status='PAID'),0) AS revenue,
                   count(*) FILTER (WHERE x.status='FAILED') AS "failedCount"
            FROM orders o JOIN hold h ON h.id=o.hold_id JOIN items i ON i.id=h.sale_item_id
            LEFT JOIN outbox_event x ON x.order_id=o.id AND x.type='OrderConfirmed'
            """, siteId, siteId);
    }

    @GetMapping("/{siteId}/events")
    List<Map<String,Object>> events(@PathVariable UUID siteId) {
        access.require(siteId);
        return sql.queryForList("""
            WITH events AS (""" + SITE_EVENTS + """
            )
            SELECT id,title,domain_key AS "domainKey",open_at AS "openAt",sale_end AS "closeAt",
                   queue_epoch AS "queueEpoch",auditorium,starts_at AS "startsAt",closed
            FROM events ORDER BY closed,sale_end,id
            """,siteId);
    }

    public record EventDraft(String title, OffsetDateTime openAt, OffsetDateTime closeAt) {}

    @PostMapping("/{siteId}/events")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> createEvent(@PathVariable UUID siteId, @RequestBody EventDraft input) {
        access.require(siteId);
        if (input.title() == null || input.title().isBlank() || input.title().strip().length() > 160
                || input.openAt() == null || input.closeAt() == null || !input.openAt().isBefore(input.closeAt()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이벤트 이름과 판매 시작·종료 시간을 확인하세요.");
        UUID id = UUID.randomUUID();
        int inserted = sql.update("""
            INSERT INTO sales_event(id,site_id,domain_key,title,open_at,close_at)
            SELECT ?,id,template_key,?,?,? FROM site WHERE id=? AND template_key='goods'
            """, id,input.title().strip(),input.openAt(),input.closeAt(),siteId);
        if (inserted == 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "좌석형 사이트에서는 상영 일정을 등록하세요.");
        access.audit(siteId,"판매 이벤트 생성",id,input.title().strip());
        return Map.of("id",id,"title",input.title().strip(),"domainKey","goods","openAt",input.openAt(),"closeAt",input.closeAt());
    }

    void requireEvent(UUID siteId, UUID eventId) {
        access.require(siteId);
        if (!Boolean.TRUE.equals(sql.queryForObject("SELECT EXISTS(SELECT 1 FROM sales_event WHERE site_id=? AND id=?)",
                Boolean.class, siteId, eventId))) throw SiteAccess.missing();
    }

    @GetMapping("/{siteId}/orders")
    List<Map<String,Object>> orders(@PathVariable UUID siteId, @RequestParam(defaultValue="false") boolean failedOnly,
                                   @RequestParam(defaultValue="0") int page) {
        access.require(siteId);
        return sql.queryForList("""
            SELECT o.id,o.status,o.amount,h.quantity,h.item_name_snapshot AS name,e.title,
                   x.id AS "outboxId",x.status AS "issueStatus",a.username,
                   o.ordered_at AS "orderedAt",o.paid_at AS "paidAt",o.payment_method AS "paymentMethod"
            """ + ORDER_SITE + """
            LEFT JOIN app_account a ON a.id=o.user_id
            WHERE e.site_id=? AND (NOT ? OR x.status='FAILED') ORDER BY h.expires_at DESC,o.id LIMIT 51 OFFSET ?
            """,
            siteId, failedOnly, offset(page));
    }

    @PostMapping("/{siteId}/outbox/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void retry(@PathVariable UUID siteId, @PathVariable UUID id) {
        access.require(siteId);
        if (sql.queryForList("SELECT x.id " + ORDER_SITE + " WHERE e.site_id=? AND x.id=?", UUID.class, siteId,id).isEmpty())
            throw SiteAccess.missing();
        if (!outbox.retry(id)) throw new ResponseStatusException(HttpStatus.CONFLICT,"실패한 발급만 재처리할 수 있습니다.");
        access.audit(siteId,"발급 재처리",id,"실패한 발급을 다시 접수했습니다.");
    }

    @GetMapping("/{siteId}/audit")
    List<Map<String,Object>> audit(@PathVariable UUID siteId,@RequestParam(defaultValue="0") int page) {
        access.require(siteId);
        return sql.queryForList("""
            SELECT id,actor,action,target_id AS target,details,occurred_at AS "occurredAt" FROM admin_audit
            WHERE site_id=? ORDER BY id DESC LIMIT 51 OFFSET ?
            """,siteId,offset(page));
    }

    private static long offset(int page) {
        if (page < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"페이지 번호를 확인하세요.");
        return page * 50L;
    }
}
