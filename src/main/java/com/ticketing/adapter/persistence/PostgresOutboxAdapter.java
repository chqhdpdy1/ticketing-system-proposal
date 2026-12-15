package com.ticketing.adapter.persistence;

import com.ticketing.core.domain.Sales.Fulfillment;
import com.ticketing.core.domain.Sales.OrderConfirmed;
import com.ticketing.core.port.FulfillmentStorePort;
import com.ticketing.core.port.OutboxStorePort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;
import java.util.function.Consumer;

public final class PostgresOutboxAdapter implements OutboxStorePort, FulfillmentStorePort {
    private record Event(UUID id, String payload, int attempts) {}

    private final JdbcTemplate sql;
    private final PostgresSalesAdapter sales;

    public PostgresOutboxAdapter(JdbcTemplate sql, PostgresSalesAdapter sales) {
        this.sql = sql;
        this.sales = sales;
    }

    @Override public boolean dispatchNext(Consumer<OrderConfirmed> handler) {
        Event[] selected = new Event[1];
        try {
            return sales.transaction(() -> {
                selected[0] = sql.query("""
                    SELECT id,payload,attempts FROM outbox_event
                    WHERE status='NEW' AND next_attempt_at <= clock_timestamp()
                    ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (r,n) -> new Event(r.getObject(1, UUID.class), r.getString(2), r.getInt(3)))
                    .stream().findFirst().orElse(null);
                if (selected[0] == null) return false;
                handler.accept(sales.decodeEvent(selected[0].payload()));
                sql.update("UPDATE outbox_event SET status='DONE',last_error=NULL WHERE id=?", selected[0].id());
                return true;
            });
        } catch (RuntimeException failure) {
            Event event = selected[0];
            if (event == null) throw failure;
            sales.transaction(() -> sql.update("""
                UPDATE outbox_event SET attempts=attempts+1,
                    status=CASE WHEN attempts>=4 THEN 'FAILED' ELSE 'NEW' END,
                    next_attempt_at=clock_timestamp() + make_interval(secs => power(2, attempts)),
                    last_error=?
                WHERE id=? AND status='NEW' AND attempts=?
                """, failure.getClass().getSimpleName(), event.id(), event.attempts()));
            return true;
        }
    }

    @Override public void save(Fulfillment result) {
        sql.update("""
            INSERT INTO fulfillment(order_id,kind,code,payload)
            VALUES (?,?,?,?::jsonb) ON CONFLICT (order_id) DO NOTHING
            """, result.payload().orderId(), result.kind(), result.code(), sales.encode(result.payload()));
    }

    @Override public boolean retry(UUID id) {
        return sql.update("""
            UPDATE outbox_event SET status='NEW', attempts=0, last_error=NULL, next_attempt_at=clock_timestamp()
            WHERE id=? AND status='FAILED'
            """, id) == 1;
    }
}
