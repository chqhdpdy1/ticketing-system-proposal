package com.ticketing.adapter.persistence;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.*;
import com.ticketing.core.port.SalesStorePort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

public final class PostgresSalesAdapter implements SalesStorePort {
    private final JdbcTemplate sql;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;

    public PostgresSalesAdapter(JdbcTemplate sql, TransactionTemplate transactions, ObjectMapper json) {
        this.sql = sql;
        this.transactions = transactions;
        this.json = json;
    }

    static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    private <T> T one(String query, RowMapper<T> mapper, Object... args) {
        return sql.query(query, mapper, args).stream().findFirst().orElse(null);
    }

    @Override public <T> T transaction(Supplier<T> work) {
        return transactions.execute(status -> work.get());
    }

    @Override public Instant now() {
        return sql.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
    }

    private static final RowMapper<SalesEvent> EVENT = (r,n) -> {
        Instant open = instant(r,"open_at");
        // A manually closed sale has no admission window, but existing holds still need its event.
        Instant close = r.getBoolean("sale_closed") ? open : instant(r,"close_at");
        return new SalesEvent(id(r,"id"), r.getString("domain_key"), r.getString("title"),
                              open, close, r.getLong("queue_epoch"));
    };

    @Override public List<SalesEvent> events() {
        return sql.query("SELECT * FROM sales_event_window ORDER BY domain_key, title, id", EVENT);
    }

    @Override public List<SalesEvent> openEvents() {
        return sql.query("""
            SELECT e.* FROM sales_event_window e JOIN site s ON s.id=e.site_id
            WHERE s.publication_state='PUBLISHED' AND e.is_open
            ORDER BY e.id
            """, EVENT);
    }

    @Override public SalesEvent event(UUID id) {
        return one("SELECT * FROM sales_event_window WHERE id=?", EVENT, id);
    }

    @Override public List<Map<String, Object>> items(UUID event) {
        return sql.queryForList("""
            SELECT s.id, s.external_ref AS "externalRef", s.name, unit_price AS "unitPrice",
                   max_per_order AS "maxPerOrder", total_qty-held_qty-sold_qty AS "availableQty"
            FROM sale_item s JOIN inventory i ON i.sale_item_id=s.id WHERE event_id=? AND s.status='ACTIVE' ORDER BY external_ref
            """, event);
    }

    @Override public UUID register(EventInput event) {
        UUID id = UUID.randomUUID();
        sql.update("INSERT INTO sales_event(id,domain_key,title,open_at,close_at,site_id) VALUES (?,?,?,?,?,(SELECT id FROM site WHERE slug='cinema'))",
                   id, event.domainKey(), event.title(), event.openAt().atOffset(ZoneOffset.UTC), event.closeAt().atOffset(ZoneOffset.UTC));
        for (ItemInput item : event.items()) {
            UUID itemId = UUID.randomUUID();
            sql.update("INSERT INTO sale_item(id,event_id,external_ref,name,unit_price,max_per_order) VALUES (?,?,?,?,?,?)",
                       itemId, id, item.externalRef(), item.name(), item.unitPrice(), item.maxPerOrder());
            sql.update("INSERT INTO inventory(sale_item_id,total_qty) VALUES (?,?)", itemId, item.totalQty());
        }
        return id;
    }

    private static final RowMapper<SaleItem> ITEM = (r,n) -> new SaleItem(id(r,"id"), id(r,"event_id"),
            r.getString("external_ref"), r.getString("name"), r.getLong("unit_price"), r.getInt("max_per_order"));

    @Override public SaleItem item(UUID id) {
        return one("SELECT * FROM sale_item WHERE id=?", ITEM, id);
    }

    @Override public SaleItem lockActiveItem(UUID eventId, UUID id) {
        return one("SELECT * FROM sale_item WHERE event_id=? AND id=? AND status='ACTIVE' FOR SHARE", ITEM, eventId, id);
    }

    @Override public Inventory lockInventory(UUID id) {
        return one("SELECT * FROM inventory WHERE sale_item_id=? FOR UPDATE", (r,n) ->
                   new Inventory(id, r.getInt("total_qty"), r.getInt("held_qty"), r.getInt("sold_qty")), id);
    }

    @Override public boolean allowNewHold(UUID userId, UUID eventId) {
        sql.update("""
            INSERT INTO site_customer(site_id,account_id)
            SELECT site_id,? FROM sales_event WHERE id=? ON CONFLICT DO NOTHING
            """, userId, eventId);
        return Boolean.TRUE.equals(one("""
            SELECT NOT c.suspended FROM site_customer c JOIN sales_event e ON e.site_id=c.site_id
            WHERE c.account_id=? AND e.id=? FOR SHARE OF c
            """, (row,n) -> row.getBoolean(1), userId, eventId));
    }

    @Override public void save(Inventory inventory) {
        sql.update("UPDATE inventory SET held_qty=?, sold_qty=? WHERE sale_item_id=?",
                   inventory.heldQty(), inventory.soldQty(), inventory.itemId());
    }

    @Override public Hold hold(UUID id, boolean lock) {
        return one("SELECT * FROM hold WHERE id=?" + (lock ? " FOR UPDATE" : ""), (r,n) ->
                   new Hold(id, id(r,"sale_item_id"), id(r,"user_id"), r.getInt("quantity"),
                            r.getLong("unit_price_snapshot"), instant(r,"expires_at"), HoldStatus.valueOf(r.getString("status"))), id);
    }

    @Override public void insert(Hold hold) {
        sql.update("""
            INSERT INTO hold(id,sale_item_id,user_id,quantity,unit_price_snapshot,expires_at,status,item_name_snapshot)
            SELECT ?,id,?,?,?,?,?,name FROM sale_item WHERE id=?
            """, hold.id(), hold.userId(), hold.quantity(), hold.unitPrice(),
                hold.expiresAt().atOffset(ZoneOffset.UTC), hold.status().name(), hold.itemId());
    }

    @Override public void updateHold(UUID id, HoldStatus status) {
        sql.update("UPDATE hold SET status=? WHERE id=?", status.name(), id);
    }

    @Override public List<UUID> expired() {
        return sql.query("SELECT id FROM hold WHERE status='ACTIVE' AND expires_at <= clock_timestamp() ORDER BY expires_at LIMIT 100",
                         (r,n) -> id(r,"id"));
    }

    private static final RowMapper<Order> ORDER = (r,n) -> new Order(id(r,"id"), id(r,"hold_id"),
        id(r,"user_id"), r.getLong("amount"), OrderStatus.valueOf(r.getString("status")));

    @Override public Order order(UUID id) { return one("SELECT * FROM orders WHERE id=?", ORDER, id); }

    @Override public Order orderByHold(UUID id, boolean lock) {
        return one("SELECT * FROM orders WHERE hold_id=?" + (lock ? " FOR UPDATE" : ""), ORDER, id);
    }

    @Override public void insert(Order order) {
        sql.update("INSERT INTO orders(id,hold_id,user_id,amount,status) VALUES (?,?,?,?,?)",
                   order.id(), order.holdId(), order.userId(), order.amount(), order.status().name());
    }

    @Override public void updateOrder(UUID id, OrderStatus status, PaymentDecision payment) {
        sql.update("""
            UPDATE orders SET status=?, payment_result=?, payment_method=?,
                paid_at=CASE WHEN ? THEN clock_timestamp() END WHERE id=?
            """, status.name(), payment == null ? null : payment.result().name(),
            payment == null || payment.method() == null ? null : payment.method().name(),
            status == OrderStatus.PAID, id);
    }

    @Override public Reply replay(UUID user, String operation, String key, String hash) {
        return one("SELECT * FROM idempotency_request WHERE user_id=? AND operation=? AND key=?", (r,n) -> {
            if (!hash.equals(r.getString("request_hash"))) return Reply.conflict("IDEMPOTENCY_MISMATCH");
            try {
                return Reply.of(r.getInt("response_status"), json.readValue(r.getString("response_json"), new TypeReference<>() {}));
            } catch (Exception e) {
                throw new IllegalStateException("Invalid stored response", e);
            }
        }, user, operation, key);
    }

    @Override public Reply once(UUID user, String operation, String key, String hash, Supplier<Reply> work) {
        int inserted = sql.update("""
            INSERT INTO idempotency_request(user_id,operation,key,request_hash) VALUES (?,?,?,?)
            ON CONFLICT DO NOTHING
            """, user, operation, key, hash);
        if (inserted == 0) return replay(user, operation, key, hash);
        Reply response = work.get();
        sql.update("UPDATE idempotency_request SET response_status=?,response_json=?::jsonb WHERE user_id=? AND operation=? AND key=?",
                   response.status(), encode(response.body()), user, operation, key);
        return response;
    }

    @Override public void append(OrderConfirmed event) {
        sql.update("INSERT INTO outbox_event(id,order_id,type,payload) VALUES (?,?,'OrderConfirmed',?::jsonb)",
                   UUID.randomUUID(), event.orderId(), encode(event));
    }

    @Override public String fulfillmentStatus(UUID orderId) {
        String status = one("SELECT status FROM outbox_event WHERE order_id=?", (r,n) -> r.getString(1), orderId);
        return status == null ? "NONE" : switch (status) {
            case "DONE" -> "ISSUED";
            case "FAILED" -> "FAILED";
            default -> "PENDING";
        };
    }

    @Override public Fulfillment fulfillment(UUID orderId) {
        return one("SELECT kind,code,payload FROM fulfillment WHERE order_id=?", (r,n) ->
                   new Fulfillment(r.getString("kind"), r.getString("code"), decodeEvent(r.getString("payload"))), orderId);
    }

    @Override public void incrementEpoch(UUID eventId) {
        sql.update("UPDATE sales_event SET queue_epoch=queue_epoch+1 WHERE id=?", eventId);
    }

    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("Cannot encode sales data", e); }
    }

    OrderConfirmed decodeEvent(String value) {
        try { return json.readValue(value, OrderConfirmed.class); }
        catch (Exception e) { throw new IllegalStateException("Cannot decode confirmed order", e); }
    }
}
