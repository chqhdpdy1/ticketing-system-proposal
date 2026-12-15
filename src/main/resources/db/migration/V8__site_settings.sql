ALTER TABLE site ADD COLUMN description text NOT NULL DEFAULT '';
ALTER TABLE site ADD COLUMN version bigint NOT NULL DEFAULT 0;
UPDATE site SET description='날짜를 골라 상영작과 예매 가능한 좌석을 확인하세요.' WHERE slug='cinema';
