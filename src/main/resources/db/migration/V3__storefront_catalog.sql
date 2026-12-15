CREATE TABLE movie (
    slug text PRIMARY KEY, title text NOT NULL, genre text NOT NULL, minutes integer NOT NULL,
    rating text NOT NULL, popularity integer NOT NULL, synopsis text NOT NULL, artwork integer NOT NULL
);
INSERT INTO movie VALUES
('starlight','별이 내리는 밤','드라마 · SF',118,'12세',1,'유성우가 쏟아지는 밤, 도시의 옥상에서 우연히 만난 두 사람. 오랜 시간 미뤄 왔던 선택들이 단 하룻밤 사이 새로운 방향으로 움직인다.',0),
('after-rain','비가 그친 자리','미스터리 · 스릴러',106,'15세',2,'매일 같은 시각에 울리는 공중전화. 빗속에서 사라진 사람의 흔적을 따라가던 사진가는 자신이 찍은 사진 안에서 낯선 단서를 발견한다.',1),
('summer-road','여름의 끝에서','로맨스 · 드라마',102,'전체',3,'낡은 차 한 대를 나눠 탄 두 친구가 마지막 여름을 만나러 해안도로로 향한다. 계획에 없던 정차마다 서로에게 하지 못한 이야기가 조금씩 열린다.',2);
ALTER TABLE screening ADD COLUMN movie_slug text REFERENCES movie;
ALTER TABLE screening ADD COLUMN auditorium text NOT NULL DEFAULT '1관';
UPDATE screening SET movie_slug='starlight', movie_title='별이 내리는 밤',
    starts_at=(CAST(clock_timestamp() AT TIME ZONE 'Asia/Seoul' AS date) + TIME '20:10') AT TIME ZONE 'Asia/Seoul'
WHERE event_id='10000000-0000-0000-0000-000000000001';

DO $$
DECLARE
    schedule record;
    event uuid;
    show_id uuid;
    item uuid;
    seat text;
BEGIN
    FOR schedule IN
        SELECT m.slug, m.title, slots.auditorium,
            ((CAST(clock_timestamp() AT TIME ZONE 'Asia/Seoul' AS date) + days.n) + slots.at) AT TIME ZONE 'Asia/Seoul' AS start_at
        FROM generate_series(0,6) days(n)
        CROSS JOIN (VALUES ('starlight','1관',TIME '13:20'),('starlight','1관',TIME '20:10'),
                           ('after-rain','2관',TIME '16:40'),('summer-road','3관',TIME '18:00')) slots(slug,auditorium,at)
        JOIN movie m ON m.slug=slots.slug
        WHERE NOT(days.n=0 AND slots.slug='starlight' AND slots.at=TIME '20:10')
    LOOP
        event := gen_random_uuid();
        show_id := gen_random_uuid();
        INSERT INTO sales_event(id,domain_key,title,open_at,close_at)
        VALUES(event,'cinema',schedule.title,clock_timestamp()-INTERVAL '1 day',schedule.start_at);
        INSERT INTO screening(id,movie_title,starts_at,event_id,movie_slug,auditorium)
        VALUES(show_id,schedule.title,schedule.start_at,event,schedule.slug,schedule.auditorium);
        FOR n IN 1..18 LOOP
            item := gen_random_uuid();
            seat := chr(65+(n-1)/6) || ((n-1)%6+1);
            INSERT INTO sale_item VALUES(item,event,seat,seat,12000,1);
            INSERT INTO inventory(sale_item_id,total_qty)
            VALUES(item, CASE WHEN schedule.slug='after-rain' AND schedule.start_at < clock_timestamp()+INTERVAL '1 day' THEN 0 ELSE 1 END);
            INSERT INTO screening_seat VALUES(show_id,seat,item);
        END LOOP;
    END LOOP;
END $$;

ALTER TABLE goods_variant ADD COLUMN slug text UNIQUE;
ALTER TABLE goods_variant ADD COLUMN description text;
ALTER TABLE goods_variant ADD COLUMN artwork integer;
ALTER TABLE goods_variant ADD COLUMN display_order integer;
UPDATE goods_variant SET slug='canvas-tote', description='두꺼운 면 캔버스에 작은 별 그래픽을 더한 토트백. 책과 태블릿을 함께 넣기 좋은 크기입니다.', artwork=3, display_order=1
WHERE sale_item_id='20000000-0000-0000-0000-000000000101';

DO $$
DECLARE
    product record;
    event uuid;
    item uuid;
BEGIN
    FOR product IN SELECT * FROM (VALUES
        ('night-tee','나이트 티셔츠','차콜 · 프리 사이즈','차콜 색상의 면 티셔츠입니다. 여유 있는 실루엣과 작은 자수 포인트를 더했습니다.',32000,40,4,2),
        ('blue-mug','코발트 머그','코발트 · 320ml','광택 있는 코발트 유약을 입힌 세라믹 머그입니다. 한 손으로 잡기 좋은 손잡이를 사용했습니다.',22000,0,5,3)
    ) AS p(slug,name,variant,description,price,qty,artwork,rank)
    LOOP
        event := gen_random_uuid();
        item := gen_random_uuid();
        INSERT INTO sales_event(id,domain_key,title,open_at,close_at)
        VALUES(event,'goods',product.name,clock_timestamp()-INTERVAL '1 day',clock_timestamp()+INTERVAL '365 days');
        INSERT INTO sale_item VALUES(item,event,product.slug,product.name,product.price,5);
        INSERT INTO inventory(sale_item_id,total_qty) VALUES(item,product.qty);
        INSERT INTO goods_variant VALUES(gen_random_uuid(),product.name,product.variant,item,
                                         product.slug,product.description,product.artwork,product.rank);
    END LOOP;
END $$;
