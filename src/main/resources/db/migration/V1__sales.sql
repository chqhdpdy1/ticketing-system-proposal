CREATE TABLE sales_event (
    id uuid PRIMARY KEY, domain_key text NOT NULL, title text NOT NULL,
    open_at timestamptz NOT NULL, close_at timestamptz NOT NULL,
    queue_epoch bigint NOT NULL DEFAULT 0, CHECK (close_at > open_at)
);
CREATE TABLE sale_item (
    id uuid PRIMARY KEY, event_id uuid NOT NULL REFERENCES sales_event,
    external_ref text NOT NULL, name text NOT NULL,
    unit_price bigint NOT NULL CHECK (unit_price >= 0),
    max_per_order integer NOT NULL CHECK (max_per_order > 0),
    UNIQUE (event_id, external_ref)
);
CREATE TABLE inventory (
    sale_item_id uuid PRIMARY KEY REFERENCES sale_item,
    total_qty integer NOT NULL CHECK (total_qty >= 0),
    held_qty integer NOT NULL DEFAULT 0 CHECK (held_qty >= 0),
    sold_qty integer NOT NULL DEFAULT 0 CHECK (sold_qty >= 0),
    CHECK (held_qty::bigint + sold_qty <= total_qty)
);
CREATE TABLE hold (
    id uuid PRIMARY KEY, sale_item_id uuid NOT NULL REFERENCES sale_item,
    user_id uuid NOT NULL, quantity integer NOT NULL CHECK (quantity > 0),
    unit_price_snapshot bigint NOT NULL CHECK (unit_price_snapshot >= 0),
    expires_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('ACTIVE','CONFIRMED','EXPIRED','RELEASED')),
    UNIQUE(id, user_id)
);
CREATE INDEX hold_expiry ON hold (status, expires_at);
CREATE TABLE orders (
    id uuid PRIMARY KEY, hold_id uuid NOT NULL UNIQUE, user_id uuid NOT NULL,
    amount bigint NOT NULL CHECK (amount >= 0), status text NOT NULL,
    payment_result text,
    FOREIGN KEY (hold_id, user_id) REFERENCES hold(id, user_id),
    CHECK (status IN ('PENDING','PAID','FAILED','EXPIRED','CANCELLED')),
    CHECK (payment_result IS NOT DISTINCT FROM CASE status WHEN 'PAID' THEN 'APPROVED' WHEN 'FAILED' THEN 'DECLINED' END)
);
CREATE TABLE idempotency_request (
    user_id uuid NOT NULL, operation text NOT NULL, key text NOT NULL,
    request_hash text NOT NULL, response_status integer, response_json jsonb,
    PRIMARY KEY(user_id, operation, key)
);
CREATE TABLE outbox_event (
    id uuid PRIMARY KEY, order_id uuid NOT NULL REFERENCES orders,
    type text NOT NULL, payload jsonb NOT NULL,
    status text NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW','DONE','FAILED')),
    attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(), last_error text,
    UNIQUE (order_id, type)
);
CREATE INDEX outbox_due ON outbox_event(status, next_attempt_at);
CREATE TABLE fulfillment (
    order_id uuid PRIMARY KEY REFERENCES orders, kind text NOT NULL,
    code text NOT NULL UNIQUE, payload jsonb NOT NULL,
    issued_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE screening (
    id uuid PRIMARY KEY, movie_title text NOT NULL, starts_at timestamptz NOT NULL,
    event_id uuid NOT NULL UNIQUE REFERENCES sales_event
);
CREATE TABLE screening_seat (
    screening_id uuid NOT NULL REFERENCES screening, seat_code text NOT NULL,
    sale_item_id uuid NOT NULL UNIQUE REFERENCES sale_item,
    PRIMARY KEY(screening_id, seat_code)
);
CREATE TABLE goods_variant (
    id uuid PRIMARY KEY, product_name text NOT NULL, option_label text NOT NULL,
    sale_item_id uuid NOT NULL UNIQUE REFERENCES sale_item
);
