-- Legacy orders did not record payment method or timestamps. Don't invent them
-- by assigning the migration time to existing rows.
ALTER TABLE orders
    ADD COLUMN ordered_at timestamptz,
    ADD COLUMN paid_at timestamptz CHECK (paid_at IS NULL OR status='PAID'),
    ADD COLUMN payment_method text CHECK (payment_method IS NULL OR (
        payment_result IS NOT NULL AND
        payment_method IN ('CARD','NAVER_PAY','KAKAO_PAY','TOSS_PAY','ALIPAY','BANK_TRANSFER')
    ));
ALTER TABLE orders ALTER COLUMN ordered_at SET DEFAULT clock_timestamp();
CREATE INDEX orders_by_buyer ON orders (user_id, ordered_at DESC NULLS LAST);
