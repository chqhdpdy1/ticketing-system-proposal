package com.ticketing.adapter.web;

import com.ticketing.core.domain.Reply;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/sites/{siteId}/cinema")
public class CinemaScheduleController {
    private final JdbcTemplate db;
    private final SiteAccess access;

    public CinemaScheduleController(JdbcTemplate db, SiteAccess access) {
        this.db = db;
        this.access = access;
    }

    public record Movie(String slug, String title, String genre, Integer minutes, String rating,
                        String synopsis, Integer artwork, Integer popularity, String posterDataUrl) {}
    public record Screening(String movieSlug, String auditorium, OffsetDateTime startsAt,
                            Integer seatCount, Integer price) {}

    private boolean cinema(UUID id) {
        access.require(id);
        return Boolean.TRUE.equals(db.queryForObject(
            "SELECT template_key='cinema' FROM site WHERE id=?", Boolean.class, id));
    }

    private static ResponseEntity<?> missing() { return SalesController.response(Reply.missing()); }
    private static ResponseEntity<?> reject(int status, String reason) {
        return ResponseEntity.status(status).body(Map.of("message", reason, "code", "CINEMA_SCHEDULE"));
    }
    private static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max;
    }
    private static boolean range(Integer value, int min, int max) {
        return value != null && value >= min && value <= max;
    }

    private void lockTimetable(UUID siteId) {
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?::text, 73102))", siteId);
    }

    @GetMapping
    public ResponseEntity<?> list(@PathVariable UUID siteId) {
        if (!cinema(siteId)) return missing();
        return ResponseEntity.ok(Map.of(
            "movies", CatalogImages.links(siteId, db.queryForList("""
                SELECT m.*,p.poster_id AS "posterId"
                FROM movie m LEFT JOIN movie_poster p ON p.site_id=m.site_id AND p.movie_slug=m.slug
                WHERE m.site_id=? ORDER BY m.archived,m.popularity,m.title
                """, siteId)),
            "sessions", db.queryForList("""
                SELECT s.screening_id AS id, s.movie_slug AS "movieSlug", s.movie_title AS title, s.auditorium,
                       s.starts_at AS "startsAt", s.closed,
                       count(ss.sale_item_id) AS "seatCount"
                FROM sales_event_window s
                LEFT JOIN screening_seat ss ON ss.screening_id=s.screening_id
                WHERE s.site_id=? AND s.domain_key='cinema' AND s.screening_id IS NOT NULL
                GROUP BY s.screening_id,s.movie_slug,s.movie_title,s.auditorium,s.starts_at,s.closed
                ORDER BY s.starts_at DESC, s.auditorium
                """, siteId)));
    }

    @PostMapping("/movies")
    @Transactional
    public ResponseEntity<?> createMovie(@PathVariable UUID siteId, @RequestBody Movie movie) {
        return saveMovie(siteId, null, movie);
    }

    @PutMapping("/movies/{slug}")
    @Transactional
    public ResponseEntity<?> editMovie(@PathVariable UUID siteId, @PathVariable String slug, @RequestBody Movie movie) {
        return saveMovie(siteId, slug, movie);
    }

    private ResponseEntity<?> saveMovie(UUID siteId, String slug, Movie m) {
        if (!cinema(siteId)) return missing();
        if (m.slug()==null || !m.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*") || m.slug().length()>100
            || (slug!=null && !slug.equals(m.slug())) || !text(m.title(),160) || !text(m.genre(),80)
            || !text(m.rating(),32) || !range(m.minutes(),1,600) || !text(m.synopsis(),5000)
            || !range(m.artwork(),0,2) || !range(m.popularity(),1,10000)) {
            return reject(400,"작품 주소, 제목, 장르, 상영 시간, 관람 등급과 소개를 확인하세요.");
        }
        // Bound and normalize uploaded images before acquiring the site's timetable lock.
        CatalogImage poster=CatalogImage.parse(m.posterDataUrl());
        lockTimetable(siteId);
        if (slug==null) {
            int inserted=db.update("""
                INSERT INTO movie(site_id,slug,title,genre,minutes,rating,synopsis,artwork,popularity)
                VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(site_id,slug) DO NOTHING
                """,siteId,m.slug(),m.title().trim(),m.genre().trim(),m.minutes(),m.rating().trim(),m.synopsis().trim(),m.artwork(),m.popularity());
            if (inserted==0) return reject(409,"이미 사용한 작품 주소입니다.");
        } else {
            int updated=db.update("""
                UPDATE movie SET title=?,genre=?,minutes=?,rating=?,synopsis=?,artwork=?,popularity=?
                WHERE site_id=? AND slug=? AND NOT archived
                """,m.title().trim(),m.genre().trim(),m.minutes(),m.rating().trim(),m.synopsis().trim(),m.artwork(),m.popularity(),siteId,slug);
            if (updated==0) return missing();
        }
        if (m.posterDataUrl()!=null) {
            if (poster==null) {
                db.update("DELETE FROM movie_poster WHERE site_id=? AND movie_slug=?",siteId,m.slug());
            } else {
                db.update("""
                    INSERT INTO movie_poster(site_id,movie_slug,poster_id,content_type,image_bytes) VALUES (?,?,?,?,?)
                    ON CONFLICT(site_id,movie_slug) DO UPDATE SET poster_id=excluded.poster_id,
                        content_type=excluded.content_type,image_bytes=excluded.image_bytes
                    """,siteId,m.slug(),UUID.randomUUID(),poster.type(),poster.bytes());
            }
        }
        access.audit(siteId,slug==null ? "MOVIE_CREATED" : "MOVIE_UPDATED",siteId,m.slug());
        var result=db.queryForMap("""
            SELECT m.slug,p.poster_id AS "posterId"
            FROM movie m LEFT JOIN movie_poster p ON p.site_id=m.site_id AND p.movie_slug=m.slug
            WHERE m.site_id=? AND m.slug=?
            """,siteId,m.slug());
        return ResponseEntity.status(slug==null ? 201 : 200).body(CatalogImages.link(siteId,result));
    }

    @DeleteMapping("/movies/{slug}")
    @Transactional
    public ResponseEntity<?> archive(@PathVariable UUID siteId, @PathVariable String slug) {
        if (!cinema(siteId)) return missing();
        lockTimetable(siteId);
        boolean selling=Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT FROM sales_event_window
              WHERE site_id=? AND movie_slug=? AND NOT closed)
            """,Boolean.class,siteId,slug));
        if (selling) return reject(409,"먼저 이 작품의 예정 회차 판매를 마감하세요.");
        if (db.update("UPDATE movie SET archived=true WHERE site_id=? AND slug=? AND NOT archived",siteId,slug)==0) return missing();
        access.audit(siteId,"MOVIE_ARCHIVED",siteId,slug);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/screenings")
    @Transactional
    public ResponseEntity<?> create(@PathVariable UUID siteId, @RequestBody Screening input) {
        return saveScreening(siteId,null,input);
    }

    @PutMapping("/screenings/{id}")
    @Transactional
    public ResponseEntity<?> reschedule(@PathVariable UUID siteId, @PathVariable UUID id, @RequestBody Screening input) {
        return saveScreening(siteId,id,input);
    }

    private ResponseEntity<?> saveScreening(UUID siteId, UUID id, Screening input) {
        if (!cinema(siteId)) return missing();
        if (!text(input.movieSlug(),100) || !text(input.auditorium(),80) || input.startsAt()==null ||
            (id==null && (!range(input.seatCount(),1,156) || !range(input.price(),0,10_000_000)))) {
            return reject(400,"작품, 상영관, 시작 시각, 좌석 수와 가격을 확인하세요.");
        }
        lockTimetable(siteId);
        OffsetDateTime now=db.queryForObject("SELECT clock_timestamp()",OffsetDateTime.class);
        if (!input.startsAt().isAfter(now)) return reject(400,"상영 시작 시각은 현재보다 늦어야 합니다.");
        var movies=db.queryForList("SELECT title,minutes FROM movie WHERE site_id=? AND slug=? AND NOT archived",siteId,input.movieSlug());
        if (movies.isEmpty()) return missing();
        var movie=movies.get(0);
        int minutes=((Number)movie.get("minutes")).intValue();
        String room=input.auditorium().trim();
        boolean overlap=Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT FROM screening s JOIN sales_event e ON s.event_id=e.id
              WHERE e.site_id=? AND s.auditorium=? AND s.id IS DISTINCT FROM ?::uuid
                AND s.starts_at < ? AND s.starts_at + s.duration_minutes * INTERVAL '1 minute' > ?)
            """,Boolean.class,siteId,room,id,input.startsAt().plusMinutes(minutes),input.startsAt()));
        if (overlap) return reject(409,"이 상영관에 시간이 겹치는 회차가 있습니다.");
        String title=(String)movie.get("title");
        if (id==null) {
            UUID event=UUID.randomUUID();
            id=UUID.randomUUID();
            db.update("INSERT INTO sales_event(id,site_id,domain_key,title,open_at,close_at) VALUES(?,?,'cinema',?,?,?)",
                event,siteId,title,now,input.startsAt());
            db.update("INSERT INTO screening(id,site_id,movie_title,starts_at,event_id,movie_slug,auditorium,duration_minutes) VALUES(?,?,?,?,?,?,?,?)",
                id,siteId,title,input.startsAt(),event,input.movieSlug(),room,minutes);
            db.update("""
                WITH seats AS (INSERT INTO sale_item(id,event_id,external_ref,name,unit_price,max_per_order)
                  SELECT gen_random_uuid(),?,code,code,?,1 FROM
                    (SELECT chr(65+(n-1)/6)||((n-1)%6+1)::text AS code FROM generate_series(1,?) n) codes
                  RETURNING id,external_ref),
                stock AS (INSERT INTO inventory(sale_item_id,total_qty) SELECT id,1 FROM seats)
                INSERT INTO screening_seat(screening_id,seat_code,sale_item_id) SELECT ?,external_ref,id FROM seats
                """,event,input.price(),input.seatCount(),id);
            access.audit(siteId,"SCREENING_CREATED",id,title);
            return ResponseEntity.status(201).body(Map.of("id",id));
        }
        var events=lockScreening(siteId,id);
        if (events.isEmpty()) return missing();
        UUID event=(UUID)events.get(0).get("event_id");
        if (Boolean.TRUE.equals(events.get(0).get("closed"))) return reject(409,"판매가 끝난 회차는 변경할 수 없습니다.");
        lockSeats(id);
        if (Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT FROM hold h JOIN screening_seat ss ON ss.sale_item_id=h.sale_item_id
              WHERE ss.screening_id=? AND h.status IN ('ACTIVE','CONFIRMED'))
            """,Boolean.class,id))) return reject(409,"선점 또는 예매된 좌석이 있는 회차는 이동할 수 없습니다.");
        db.update("UPDATE screening SET movie_title=?,starts_at=?,movie_slug=?,auditorium=?,duration_minutes=? WHERE id=?",
            title,input.startsAt(),input.movieSlug(),room,minutes,id);
        db.update("UPDATE sales_event SET title=?,close_at=? WHERE id=?",title,input.startsAt(),event);
        access.audit(siteId,"SCREENING_UPDATED",id,title);
        return ResponseEntity.ok(Map.of("id",id));
    }

    private List<Map<String,Object>> lockScreening(UUID siteId,UUID id) {
        return db.queryForList("""
            SELECT s.event_id,e.closed
            FROM screening s JOIN sales_event_window e ON e.screening_id=s.id
            WHERE s.id=? AND e.site_id=? AND e.domain_key='cinema' FOR UPDATE OF s
            """,id,siteId);
    }

    private void lockSeats(UUID id) {
        db.queryForList("""
            SELECT i.sale_item_id FROM inventory i JOIN screening_seat ss ON ss.sale_item_id=i.sale_item_id
            WHERE ss.screening_id=? ORDER BY i.sale_item_id FOR UPDATE OF i
            """,id);
    }

    @DeleteMapping("/screenings/{id}")
    @Transactional
    public ResponseEntity<?> close(@PathVariable UUID siteId,@PathVariable UUID id) {
        if (!cinema(siteId)) return missing();
        lockTimetable(siteId);
        var events=lockScreening(siteId,id);
        if (events.isEmpty()) return missing();
        lockSeats(id);
        UUID event=(UUID)events.get(0).get("event_id");
        db.update("""
            UPDATE sales_event SET open_at=LEAST(open_at,statement_timestamp()-INTERVAL '1 microsecond'),
                                   close_at=LEAST(close_at,statement_timestamp()) WHERE id=?
            """,event);
        if (db.update("UPDATE screening SET sale_closed=true WHERE id=? AND NOT sale_closed",id)>0)
            access.audit(siteId,"SCREENING_CLOSED",id,"판매 마감");
        return ResponseEntity.noContent().build();
    }
}
