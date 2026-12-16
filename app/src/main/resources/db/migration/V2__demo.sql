INSERT INTO sales_event VALUES
('10000000-0000-0000-0000-000000000001','cinema','별빛 극장',clock_timestamp() - interval '1 day',clock_timestamp() + interval '365 days',0),
('10000000-0000-0000-0000-000000000002','goods','스튜디오 굿즈',clock_timestamp() - interval '1 day',clock_timestamp() + interval '365 days',0);
INSERT INTO sale_item
SELECT ('20000000-0000-0000-0000-' || lpad(n::text,12,'0'))::uuid,
       '10000000-0000-0000-0000-000000000001', chr(65+(n-1)/6) || ((n-1)%6+1), chr(65+(n-1)/6) || ((n-1)%6+1), 12000, 1
FROM generate_series(1,18) n;
INSERT INTO sale_item VALUES
('20000000-0000-0000-0000-000000000101','10000000-0000-0000-0000-000000000002','canvas-tote','캔버스 토트백',18000,5);
INSERT INTO inventory(sale_item_id,total_qty)
SELECT id, CASE WHEN max_per_order=1 THEN 1 ELSE 100 END FROM sale_item;
INSERT INTO screening VALUES ('30000000-0000-0000-0000-000000000001','별빛 극장',clock_timestamp() + interval '365 days','10000000-0000-0000-0000-000000000001');
INSERT INTO screening_seat SELECT '30000000-0000-0000-0000-000000000001',external_ref,id FROM sale_item WHERE max_per_order=1;
INSERT INTO goods_variant VALUES ('30000000-0000-0000-0000-000000000002','캔버스 토트백','내추럴','20000000-0000-0000-0000-000000000101');
