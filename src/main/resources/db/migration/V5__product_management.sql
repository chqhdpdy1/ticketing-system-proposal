ALTER TABLE sale_item
    ADD COLUMN description text NOT NULL DEFAULT '',
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','PAUSED','REMOVED')),
    ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE inventory ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE hold ADD COLUMN item_name_snapshot text;
UPDATE hold h SET item_name_snapshot=s.name FROM sale_item s WHERE s.id=h.sale_item_id;
ALTER TABLE hold ALTER COLUMN item_name_snapshot SET NOT NULL;
