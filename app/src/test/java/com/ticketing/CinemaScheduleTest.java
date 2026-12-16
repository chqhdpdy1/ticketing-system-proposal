package com.ticketing;

import com.ticketing.adapter.web.CinemaScheduleController;
import com.ticketing.adapter.web.CinemaScheduleController.Movie;
import com.ticketing.adapter.web.CinemaScheduleController.Screening;
import com.ticketing.adapter.web.SiteAccess;
import com.ticketing.bootstrap.TicketingApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes=TicketingApplication.class, properties="ticketing.jobs-enabled=false")
@Transactional
class CinemaScheduleTest {
    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry config) {
        SalesAcceptanceTest.infrastructure(config);
    }

    @Autowired CinemaScheduleController cinema;
    @Autowired JdbcTemplate db;

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("admin",""));
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    @Test void preventsConflictsAndKeepsPreviouslyBookedSeatsWhenClosingSales() {
        UUID site=SiteAccess.CINEMA;
        var movie=new Movie("schedule-test","시험 작품","드라마",90,"전체","소개",0,30,null);
        assertThat(cinema.createMovie(site,movie).getStatusCode().value()).isEqualTo(201);
        assertThat(cinema.createMovie(site,movie).getStatusCode().value()).isEqualTo(409);
        var start=OffsetDateTime.now().plusDays(15);
        var schedule=new Screening(movie.slug(),"검증관",start,12,13000);
        var created=cinema.create(site,schedule);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        UUID id=(UUID)((Map<?,?>)created.getBody()).get("id");
        assertThat(cinema.list(site).getStatusCode().value()).isEqualTo(200);
        assertThat(db.queryForObject("SELECT count(*) FROM screening_seat WHERE screening_id=?",Integer.class,id)).isEqualTo(12);
        assertThat(cinema.create(site,schedule).getStatusCode().value()).isEqualTo(409);
        assertThat(cinema.archive(site,movie.slug()).getStatusCode().value()).isEqualTo(409);
        var moved=new Screening(movie.slug(),"검증관",start.plusHours(1),null,null);
        assertThat(cinema.reschedule(site,id,moved).getStatusCode().value()).isEqualTo(200);

        UUID seat=db.queryForObject("SELECT sale_item_id FROM screening_seat WHERE screening_id=? ORDER BY seat_code LIMIT 1",UUID.class,id);
        UUID hold=UUID.randomUUID();
        db.update("UPDATE inventory SET held_qty=1 WHERE sale_item_id=?",seat);
        db.update("""
            INSERT INTO hold(id,sale_item_id,user_id,quantity,unit_price_snapshot,item_name_snapshot,expires_at,status)
            VALUES(?,?,?,1,13000,'A1',clock_timestamp()+INTERVAL '5 minutes','ACTIVE')
            """,hold,seat,UUID.randomUUID());
        assertThat(cinema.reschedule(site,id,schedule).getStatusCode().value()).isEqualTo(409);
        assertThat(cinema.close(site,id).getStatusCode().value()).isEqualTo(204);
        assertThat(cinema.archive(site,movie.slug()).getStatusCode().value()).isEqualTo(204);
        assertThat(db.queryForObject("SELECT status FROM hold WHERE id=?",String.class,hold)).isEqualTo("ACTIVE");
        assertThat(db.queryForObject("SELECT close_at<=clock_timestamp() FROM sales_event e JOIN screening s ON e.id=s.event_id WHERE s.id=?",
            Boolean.class,id)).isTrue();
    }
}
