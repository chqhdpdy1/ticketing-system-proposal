package com.ticketing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.bootstrap.TicketingApplication;
import com.ticketing.core.application.HoldService;
import com.ticketing.core.application.OrderService;
import com.ticketing.core.application.OutboxDispatcher;
import com.ticketing.core.application.QueueService;
import com.ticketing.core.domain.Sales.Payment;
import com.ticketing.core.port.QueuePort;
import com.ticketing.core.port.SalesStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes=TicketingApplication.class, properties="ticketing.jobs-enabled=false")
@AutoConfigureMockMvc
@Transactional
class CustomerAccountTest {
    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry properties) { SalesAcceptanceTest.infrastructure(properties); }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate sql;
    @Autowired SalesStorePort sales;
    @Autowired OrderService orders;
    @Autowired QueueService queues;
    @Autowired OutboxDispatcher outbox;
    @Autowired QueuePort queuePort;

    @Test void registrationLoginAndSitePurchaseRestrictions() throws Exception {
        String username = "account_" + UUID.randomUUID().toString().substring(0,8);
        var buyer = new MockHttpSession();
        String registration = json.writeValueAsString(Map.of("username",username,"password","sign-in-test"));
        mvc.perform(post("/api/accounts").contentType("application/json").content(registration))
            .andExpect(status().is4xxClientError());
        for (int expected : new int[]{201,409}) {
            mvc.perform(post("/api/accounts").session(buyer).header("X-CSRF-TOKEN",csrf(buyer))
                .contentType("application/json").content(registration)).andExpect(status().is(expected));
        }
        login(buyer, username, "sign-in-test");
        UUID user = sql.queryForObject("SELECT id FROM app_account WHERE username=?",UUID.class,username);
        UUID site = sql.queryForObject("SELECT id FROM site WHERE slug='cinema'",UUID.class);
        String path = "/api/admin/sites/" + site + "/customers/" + user;
        mvc.perform(get(path + "/orders").session(buyer)).andExpect(status().isForbidden());
        var admin = new MockHttpSession();
        login(admin,"admin","ticketing-demo");

        UUID event = UUID.randomUUID(), item = UUID.randomUUID();
        sql.update("""
            INSERT INTO sales_event(id,site_id,domain_key,title,open_at,close_at)
            VALUES (?,?,'cinema','account test',now()-interval '1 hour',now()+interval '1 hour')
            """,event,site);
        sql.update("INSERT INTO sale_item(id,event_id,external_ref,name,unit_price,max_per_order) VALUES (?,?,'a','A',100,1)",item,event);
        sql.update("INSERT INTO inventory(sale_item_id,total_qty) VALUES (?,3)",item);
        var queue = mock(QueuePort.class);
        when(queue.valid(event,0,user,"lease")).thenReturn(true);
        var holds = new HoldService(sales,queue,60);
        var original = holds.create(user,event,item,1,"original","lease");
        assertThat(original.status()).isEqualTo(201);
        changeStatus(admin,path,true);
        assertThat(holds.create(user,event,item,1,"blocked","lease").status()).isEqualTo(403);
        var order = orders.create(user,(UUID)original.body().get("holdId"),"checkout");
        assertThat(order.status()).isEqualTo(201);
        assertThat(orders.pay(user,(UUID)order.body().get("orderId"),Payment.APPROVED,"payment").status()).isEqualTo(200);
        sql.update("UPDATE sale_item SET name='renamed' WHERE id=?",item);
        mvc.perform(get(path + "/orders").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].status").value("PAID"))
            .andExpect(jsonPath("$[0].name").value("A"));
        changeStatus(admin,path,false);
        assertThat(holds.create(user,event,item,1,"blocked","lease").status()).isEqualTo(201);
    }

    private String csrf(MockHttpSession session) throws Exception {
        var result = mvc.perform(get("/api/me").session(session)).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).get("csrfToken").asText();
    }

    @Test void platformCreationAndMembershipApplyToExistingSessions() throws Exception {
        var platform = new MockHttpSession();
        var manager = new MockHttpSession();
        login(platform,"admin","ticketing-demo");
        login(manager,"buyer1","ticketing-demo");
        mvc.perform(get("/api/platform/sites").session(manager)).andExpect(status().isForbidden());

        UUID buyer = sql.queryForObject("SELECT id FROM app_account WHERE username='buyer1'", UUID.class);
        UUID replacement = sql.queryForObject("SELECT id FROM app_account WHERE username='buyer2'", UUID.class);
        String slug = "platform-" + UUID.randomUUID();
        String body = json.writeValueAsString(Map.of(
            "name", "New site", "slug", slug, "templateKey", "goods", "initialManagerId", buyer));
        var created = mvc.perform(post("/api/admin/sites").session(platform).header("X-CSRF-TOKEN",csrf(platform))
            .contentType("application/json").content(body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.publicationState").value("DRAFT")).andReturn();
        String siteId = json.readTree(created.getResponse().getContentAsByteArray()).get("id").asText();
        String site = "/api/admin/sites/" + siteId;

        mvc.perform(get(site + "/events").session(manager)).andExpect(status().isOk());
        mvc.perform(get(site + "/events").session(platform)).andExpect(status().isNotFound());
        mvc.perform(get(site + "/overview").session(manager)).andExpect(status().isOk())
            .andExpect(jsonPath("$.customerCount").value(0)).andExpect(jsonPath("$.eventCount").value(0))
            .andExpect(jsonPath("$.itemCount").value(0)).andExpect(jsonPath("$.revenue").value(0));
        mvc.perform(get(site + "/overview").session(platform)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/sites").session(manager)).andExpect(jsonPath("$[0].id").value(siteId));
        mvc.perform(put(site + "/members/" + replacement).session(platform).header("X-CSRF-TOKEN",csrf(platform)))
            .andExpect(status().isNoContent());
        mvc.perform(delete(site + "/members/" + buyer).session(platform).header("X-CSRF-TOKEN",csrf(platform)))
            .andExpect(status().isNoContent());
        mvc.perform(get(site + "/events").session(manager)).andExpect(status().isForbidden());
        mvc.perform(get(site + "/overview").session(manager)).andExpect(status().isForbidden());
        mvc.perform(delete(site + "/members/" + replacement).session(platform).header("X-CSRF-TOKEN",csrf(platform)))
            .andExpect(status().isConflict());
    }

    @Test void publishingSeparatesDraftFromPublicAndClosesNewSalesOnUnpublish() throws Exception {
        var manager = new MockHttpSession();
        var buyer = new MockHttpSession();
        login(manager, "admin", "ticketing-demo");
        login(buyer, "buyer1", "ticketing-demo");
        UUID cinema = sql.queryForObject("SELECT id FROM site WHERE slug='cinema'", UUID.class);
        String publicName = sql.queryForObject("SELECT published_name FROM site WHERE id=?", String.class, cinema);
        long version = sql.queryForObject("SELECT version FROM site WHERE id=?", Long.class, cinema);
        String path = "/api/admin/sites/" + cinema;
        String publicPath = "/api/sites/cinema/catalog";
        String draft = json.writeValueAsString(Map.of("name","Draft cinema","description","New homepage","version",version));

        mvc.perform(patch(path + "/config").session(manager).header("X-CSRF-TOKEN", csrf(manager))
            .contentType("application/json").content(draft)).andExpect(status().isOk());
        mvc.perform(get(path + "/preview").session(buyer)).andExpect(status().isForbidden());
        mvc.perform(get(path + "/preview").session(manager)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.site.name").value("Draft cinema"));
        mvc.perform(get(publicPath)).andExpect(status().isOk()).andExpect(jsonPath("$.site.name").value(publicName));
        mvc.perform(post(path + "/publish").session(manager).header("X-CSRF-TOKEN", csrf(manager))
            .contentType("application/json").content(json.writeValueAsString(Map.of("version",version + 1))))
            .andExpect(status().isOk());
        mvc.perform(get(publicPath)).andExpect(status().isOk()).andExpect(jsonPath("$.site.name").value("Draft cinema"));

        mvc.perform(post(path + "/unpublish").session(manager).header("X-CSRF-TOKEN", csrf(manager))
            .contentType("application/json").content(json.writeValueAsString(Map.of("version",version + 2))))
            .andExpect(status().isOk());
        mvc.perform(get("/api/storefront/cinema")).andExpect(status().isNotFound());
        UUID event = sql.queryForObject("SELECT id FROM sales_event WHERE site_id=? LIMIT 1", UUID.class, cinema);
        mvc.perform(post("/api/events/" + event + "/queue").session(buyer).header("X-CSRF-TOKEN", csrf(buyer)))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/ready")).andExpect(status().isOk());
        mvc.perform(post(path + "/publish").session(manager).header("X-CSRF-TOKEN", csrf(manager))
            .contentType("application/json").content(json.writeValueAsString(Map.of("version",version + 1))))
            .andExpect(status().isConflict());
    }

    @Test void cinemaCatalogAndTimetableAreScopedToEachSite() throws Exception {
        var admin = new MockHttpSession();
        login(admin, "admin", "ticketing-demo");
        UUID manager = sql.queryForObject("SELECT id FROM app_account WHERE username='admin'", UUID.class);
        var startsAt = java.time.OffsetDateTime.now().plusDays(10).toString();
        for (String name : new String[]{"Cinema A", "Cinema B"}) {
            String slug = "cinema-" + UUID.randomUUID();
            var result = mvc.perform(post("/api/admin/sites").session(admin).header("X-CSRF-TOKEN", csrf(admin))
                .contentType("application/json").content(json.writeValueAsString(Map.of(
                    "name", name, "slug", slug, "templateKey", "cinema", "initialManagerId", manager))))
                .andExpect(status().isCreated()).andReturn();
            String id = json.readTree(result.getResponse().getContentAsByteArray()).get("id").asText();
            String path = "/api/admin/sites/" + id;
            String publicPath = "/api/sites/" + slug + "/catalog";
            mvc.perform(get(publicPath)).andExpect(status().isNotFound());
            mvc.perform(post(path + "/cinema/movies").session(admin).header("X-CSRF-TOKEN", csrf(admin))
                .contentType("application/json").content(json.writeValueAsString(Map.of(
                    "slug", "starlight", "title", name, "genre", "Drama", "minutes", 90,
                    "rating", "12", "synopsis", "Synopsis", "artwork", 0, "popularity", 1))))
                .andExpect(status().isCreated());
            mvc.perform(post(path + "/cinema/screenings").session(admin).header("X-CSRF-TOKEN", csrf(admin))
                .contentType("application/json").content(json.writeValueAsString(Map.of(
                    "movieSlug", "starlight", "auditorium", "1관", "startsAt", startsAt, "seatCount", 2, "price", 1000))))
                .andExpect(status().isCreated());
            UUID event = sql.queryForObject("SELECT id FROM sales_event WHERE site_id=?::uuid", UUID.class, id);
            mvc.perform(get(path + "/events").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].title").value(name))
                .andExpect(jsonPath("$[0].auditorium").value("1관")).andExpect(jsonPath("$[0].startsAt").isString());
            mvc.perform(get(path + "/overview").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.eventCount").value(1)).andExpect(jsonPath("$.activeEventCount").value(1))
                .andExpect(jsonPath("$.itemCount").value(2)).andExpect(jsonPath("$.activeItemCount").value(2));
            String items = "/events/" + event + "/items";
            mvc.perform(get("/api/sites/" + slug + items)).andExpect(status().isNotFound());
            mvc.perform(get("/api" + items)).andExpect(status().isNotFound());
            mvc.perform(post(path + "/publish").session(admin).header("X-CSRF-TOKEN", csrf(admin))
                .contentType("application/json").content("{\"version\":0}")).andExpect(status().isOk());
            mvc.perform(get(publicPath)).andExpect(status().isOk()).andExpect(jsonPath("$.movies.length()").value(1))
                .andExpect(jsonPath("$.movies[0].title").value(name)).andExpect(jsonPath("$.sessions.length()").value(1));
            mvc.perform(get("/api/sites/" + slug + items)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
            mvc.perform(get("/api/sites/cinema" + items)).andExpect(status().isNotFound());
            // Initially seeded demo events may have a later close time than their screening.
            sql.update("UPDATE screening SET starts_at=statement_timestamp()-interval '1 minute' WHERE event_id=?",event);
            mvc.perform(get(path + "/events").session(admin)).andExpect(jsonPath("$[0].closed").value(true));
            mvc.perform(get(path + "/overview").session(admin)).andExpect(jsonPath("$.activeEventCount").value(0));
        }
    }

    private void login(MockHttpSession session,String user,String password) throws Exception {
        mvc.perform(post("/login").session(session).header("X-CSRF-TOKEN",csrf(session))
            .param("username",user).param("password",password)).andExpect(status().isNoContent());
    }

    private static String image(String format, int width) throws Exception {
        var photo = new BufferedImage(width, 3, BufferedImage.TYPE_INT_RGB);
        photo.setRGB(0, 0, 0xfe8110);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(photo, format, bytes);
        return "data:image/" + format + ";base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    @Test void moviePosterFollowsPublicationReplacementAndArchiving() throws Exception {
        var admin = new MockHttpSession();
        var visitor = new MockHttpSession();
        login(admin,"admin","ticketing-demo");
        login(visitor,"buyer1","ticketing-demo");
        UUID manager = sql.queryForObject("SELECT id FROM app_account WHERE username='admin'", UUID.class);
        String slug = "posters-" + UUID.randomUUID();
        String site = submit(admin,"/api/admin/sites",Map.of("name","Posters","slug",slug,"templateKey","cinema",
            "initialManagerId",manager),201).path("id").asText();
        String manage = "/api/admin/sites/" + site;
        String cinema = manage + "/cinema";
        String edit = cinema + "/movies/starlight";
        String catalog = "/api/sites/" + slug + "/catalog";
        var film = new java.util.LinkedHashMap<String,Object>(Map.of("slug","starlight","title","Poster Test",
            "genre","Drama","minutes",95,"rating","12","synopsis","Story","artwork",2,"popularity",1));
        film.put("posterDataUrl",image("png",10));
        String first = submit(admin,cinema+"/movies",film,201).get("posterUrl").asText();
        assertThat(first).startsWith("/api/movie-posters/" + site + "/");
        mvc.perform(get(first)).andExpect(status().isNotFound());
        mvc.perform(get(first).session(visitor)).andExpect(status().isNotFound());
        mvc.perform(get(first).session(admin)).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        mvc.perform(get(cinema).session(admin)).andExpect(jsonPath("$.movies[0].posterUrl").value(first));
        mvc.perform(get(manage+"/preview").session(admin)).andExpect(jsonPath("$.movies[0].posterUrl").value(first));
        submit(admin,manage+"/publish",Map.of("version",0),200);
        mvc.perform(get(first)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(get(first.replace(site,"00000000-0000-0000-0000-000000000001"))).andExpect(status().isNotFound());
        mvc.perform(get(catalog)).andExpect(jsonPath("$.movies[0].posterUrl").value(first));
        film.remove("posterDataUrl");
        mvc.perform(put(edit).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content(json.writeValueAsString(film))).andExpect(status().isOk()).andExpect(jsonPath("$.posterUrl").value(first));
        film.put("posterDataUrl","data:image/png;base64,AAAA");
        mvc.perform(put(edit).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content(json.writeValueAsString(film))).andExpect(status().isBadRequest());
        mvc.perform(get(first)).andExpect(status().isOk());
        film.put("posterDataUrl","");
        mvc.perform(put(edit).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content(json.writeValueAsString(film))).andExpect(status().isOk()).andExpect(jsonPath("$.posterUrl").doesNotExist());
        mvc.perform(get(first)).andExpect(status().isNotFound());
        mvc.perform(get(catalog)).andExpect(jsonPath("$.movies[0].artwork").value(2));
        film.put("posterDataUrl",image("jpeg",10));
        var replaced = mvc.perform(put(edit).session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .contentType("application/json").content(json.writeValueAsString(film))).andExpect(status().isOk()).andReturn();
        String second = json.readTree(replaced.getResponse().getContentAsByteArray()).get("posterUrl").asText();
        assertThat(second).isNotEqualTo(first);
        mvc.perform(get(second)).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"));
        String screening = submit(admin,cinema+"/screenings",Map.of("movieSlug","starlight","auditorium","1",
            "startsAt",java.time.OffsetDateTime.now().plusDays(10).toString(),"seatCount",1,"price",1000),201).get("id").asText();
        UUID hold = UUID.randomUUID();
        sql.update("""
            INSERT INTO hold(id,sale_item_id,user_id,quantity,unit_price_snapshot,item_name_snapshot,expires_at,status)
            SELECT ?,sale_item_id,?,1,1000,'A1',clock_timestamp()+INTERVAL '5 minutes','CONFIRMED'
            FROM screening_seat WHERE screening_id=?::uuid
            """,hold,manager,screening);
        sql.update("""
            INSERT INTO orders(id,hold_id,user_id,amount,status,payment_result) VALUES(?,?,?,1000,'PAID','APPROVED')
            """,UUID.randomUUID(),hold,manager);
        String account = "/api/sites/" + slug + "/me";
        mvc.perform(get(account).session(admin)).andExpect(jsonPath("$.orders[0].posterUrl").value(second));
        mvc.perform(delete(cinema+"/screenings/"+screening).session(admin).header("X-CSRF-TOKEN",csrf(admin)))
            .andExpect(status().isNoContent());
        mvc.perform(delete(edit).session(admin).header("X-CSRF-TOKEN",csrf(admin))).andExpect(status().isNoContent());
        mvc.perform(get(second)).andExpect(status().isNotFound());
        mvc.perform(get(second).session(admin)).andExpect(status().isOk());
        mvc.perform(get(catalog)).andExpect(jsonPath("$.movies").isEmpty());
        mvc.perform(get(account).session(admin)).andExpect(jsonPath("$.orders[0].posterUrl").doesNotExist())
            .andExpect(jsonPath("$.orders[0].artwork").value(2));
        assertThat(mvc.perform(get(manage+"/audit").session(admin)).andReturn().getResponse().getContentAsString())
            .doesNotContain("base64");
    }

    @Test void productPhotosFollowSiteVisibilityAndItemVersions() throws Exception {
        var admin = new MockHttpSession();
        var other = new MockHttpSession();
        login(admin,"admin","ticketing-demo");
        login(other,"buyer1","ticketing-demo");
        UUID manager = sql.queryForObject("SELECT id FROM app_account WHERE username='admin'", UUID.class);
        String slug = "photos-" + UUID.randomUUID();
        String site = submit(admin,"/api/admin/sites",Map.of("name","Photos","slug",slug,"templateKey","goods",
            "initialManagerId",manager),201).path("id").asText();
        String manage = "/api/admin/sites/" + site;
        var now = java.time.OffsetDateTime.now();
        String event = submit(admin,manage + "/events",Map.of("title","Photos",
            "openAt",now.minusDays(1).toString(),"closeAt",now.plusDays(1).toString()),201).path("id").asText();
        String items = manage + "/events/" + event + "/items";
        String key = UUID.randomUUID().toString();
        String png = image("png",4);
        String payload = json.writeValueAsString(Map.of("name","Bag","externalRef","bag","totalQty",2,
            "maxPerOrder",1,"unitPrice",3500,"imageDataUrl",png));
        var created = mvc.perform(post(items).session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .header("Idempotency-Key",key).contentType("application/json").content(payload))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.imageUrl").isString()).andReturn();
        var product = json.readTree(created.getResponse().getContentAsByteArray());
        String item = manage + "/items/" + product.path("id").asText();
        String url = product.path("imageUrl").asText();
        mvc.perform(post(items).session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .header("Idempotency-Key",key).contentType("application/json").content(payload))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.imageUrl").value(url));
        String jpeg = image("jpeg",5);
        mvc.perform(post(items).session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .header("Idempotency-Key",key).contentType("application/json").content(payload.replace(png,jpeg)))
            .andExpect(status().isConflict());
        assertThat(sql.queryForObject("SELECT request_hash || response_json FROM idempotency_request WHERE key=?",
            String.class,key)).doesNotContain("base64");
        mvc.perform(get(items).session(admin)).andExpect(jsonPath("$.items[0].imageUrl").value(url));
        mvc.perform(get(url).session(admin)).andExpect(status().isOk()).andExpect(content().contentType("image/png"))
            .andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(get(url).session(other)).andExpect(status().isNotFound());
        mvc.perform(get(url)).andExpect(status().isNotFound());
        for (String bad : new String[]{"https://example.com/picture.jpg", "data:image/png;base64,AAAA",
                png.replace("image/png","image/jpeg"),image("png",1201)}) {
            mvc.perform(patch(item).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
                .content(json.writeValueAsString(Map.of("version",0,"imageDataUrl",bad))))
                .andExpect(status().isBadRequest());
        }
        mvc.perform(patch(item).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content("{\"version\":0,\"status\":\"ACTIVE\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.imageUrl").value(url));
        mvc.perform(get(manage+"/preview").session(admin)).andExpect(jsonPath("$.items[0].imageUrl").value(url));
        mvc.perform(get(url)).andExpect(status().isNotFound());
        submit(admin,manage+"/publish",Map.of("version",0),200);
        mvc.perform(get(url)).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        mvc.perform(get(url.replace(site,UUID.randomUUID().toString()))).andExpect(status().isNotFound());
        mvc.perform(get("/api/sites/"+slug+"/catalog")).andExpect(jsonPath("$.items[0].imageUrl").value(url));
        mvc.perform(patch(item).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content("{\"version\":0,\"imageDataUrl\":\"\"}")).andExpect(status().isConflict());
        var changed = mvc.perform(patch(item).session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .contentType("application/json").content(json.writeValueAsString(Map.of("version",1,"imageDataUrl",jpeg))))
            .andExpect(status().isOk()).andReturn();
        String updated = json.readTree(changed.getResponse().getContentAsByteArray()).path("imageUrl").asText();
        mvc.perform(get(url)).andExpect(status().isNotFound());
        mvc.perform(get(updated)).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"));
        submit(admin,manage+"/unpublish",Map.of("version",1),200);
        mvc.perform(get(updated)).andExpect(status().isNotFound());
        mvc.perform(patch(item).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content("{\"version\":2,\"imageDataUrl\":\"\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.imageUrl").doesNotExist());
        mvc.perform(get(updated).session(admin)).andExpect(status().isNotFound());
        assertThat(mvc.perform(get(manage+"/audit").session(admin)).andReturn().getResponse().getContentAsString())
            .doesNotContain("base64");
    }

    @Test void scopedGoodsPurchaseSurvivesUnpublishAndRejectsOtherSitePaths() throws Exception {
        var admin = new MockHttpSession();
        var buyer = new MockHttpSession();
        login(admin, "admin", "ticketing-demo");
        UUID manager = sql.queryForObject("SELECT id FROM app_account WHERE username='admin'", UUID.class);
        String slug = "shop-" + UUID.randomUUID();
        String sites = "/api/admin/sites";
        String id = submit(admin, sites, Map.of("slug",slug,"name","Scoped shop","templateKey","goods",
            "initialManagerId",manager),201).get("id").asText();
        String manage = sites + "/" + id;
        String shop = "/api/sites/" + slug;
        var now = java.time.OffsetDateTime.now();
        String event = submit(admin,manage + "/events",Map.of("title","Shop sale","openAt",now.minusMinutes(1).toString(),
            "closeAt",now.plusMinutes(10).toString()),201).get("id").asText();
        String item = submit(admin,manage + "/events/" + event + "/items",Map.of("externalRef","goods","name","Goods",
            "unitPrice",1200,"maxPerOrder",3,"totalQty",5),201).get("id").asText();
        mvc.perform(get(manage + "/overview").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.itemCount").value(1)).andExpect(jsonPath("$.activeItemCount").value(0));
        UUID cinema = sql.queryForObject("SELECT id FROM site WHERE slug='cinema'", UUID.class);
        String cinemaAdmin = sites + "/" + cinema;
        mvc.perform(get(cinemaAdmin + "/items/" + item).session(admin)).andExpect(status().isNotFound());
        mvc.perform(put(manage + "/items/" + item + "/inventory").session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json")
            .content("{\"version\":0,\"totalQty\":6,\"reason\":\"Second batch\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.totalQty").value(6));
        mvc.perform(get(manage + "/audit").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].action").value("INVENTORY_ADJUST"));
        mvc.perform(get(cinemaAdmin + "/audit").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.target == '" + item + "')]").isEmpty());
        mvc.perform(patch(manage + "/items/" + item).session(admin).header("X-CSRF-TOKEN",csrf(admin))
            .contentType("application/json").content("{\"version\":0,\"status\":\"ACTIVE\"}")).andExpect(status().isOk());
        submit(admin,manage + "/publish",Map.of("version",0),200);

        String username = "shop_" + UUID.randomUUID().toString().replace("-", "").substring(0,12);
        submit(buyer,shop + "/accounts",Map.of("username",username,"password","test-shop-pass"),201);
        login(buyer,username,"test-shop-pass");
        assertThat(sql.queryForObject("""
            SELECT count(*) FROM site_customer c JOIN app_account a ON a.id=c.account_id WHERE a.username=?
            """, Integer.class,username)).isEqualTo(1);

        queuePort.initialize(UUID.fromString(event),0);
        String purchase = shop + "/events/" + event;
        mvc.perform(post(purchase + "/queue").session(buyer).header("X-CSRF-TOKEN",csrf(buyer))).andExpect(status().isOk());
        queues.tick();
        var queue = mvc.perform(get(purchase + "/queue/me").session(buyer)).andExpect(status().isOk()).andReturn();
        String lease = json.readTree(queue.getResponse().getContentAsByteArray()).get("leaseToken").asText();
        var hold = mvc.perform(post(purchase + "/holds").session(buyer).header("X-CSRF-TOKEN",csrf(buyer))
            .header("Idempotency-Key",UUID.randomUUID().toString()).header("X-Queue-Token",lease)
            .contentType("application/json").content(json.writeValueAsString(Map.of("saleItemId",item,"quantity",2))))
            .andExpect(status().isCreated()).andReturn();
        String holdId = json.readTree(hold.getResponse().getContentAsByteArray()).get("holdId").asText();
        submit(admin,manage + "/unpublish",Map.of("version",1),200);
        mvc.perform(post(purchase + "/queue").session(buyer).header("X-CSRF-TOKEN",csrf(buyer))).andExpect(status().isNotFound());
        submit(buyer,"/api/sites/cinema/orders",Map.of("holdId",holdId),404);
        submit(buyer,"/api/orders",Map.of("holdId",holdId),404);
        String orderId = submit(buyer,shop + "/orders",Map.of("holdId",holdId),201).get("orderId").asText();
        mvc.perform(get(manage + "/overview").session(buyer)).andExpect(status().isForbidden());
        mvc.perform(get(manage + "/overview").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.paidCount").value(0)).andExpect(jsonPath("$.revenue").value(0));
        submit(buyer,shop + "/orders/" + orderId + "/pay",Map.of("mockResult","APPROVED","paymentMethod","NAVER_PAY"),200);
        UUID failed = sql.queryForObject("""
            UPDATE outbox_event SET status='FAILED' WHERE order_id=?::uuid RETURNING id
            """, UUID.class, orderId);
        mvc.perform(get(manage + "/overview").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.failedCount").value(1)).andExpect(jsonPath("$.customerCount").value(1))
            .andExpect(jsonPath("$.paidCount").value(1)).andExpect(jsonPath("$.revenue").value(2400));
        mvc.perform(post(manage + "/outbox/" + failed + "/retry").session(admin).header("X-CSRF-TOKEN",csrf(admin)))
            .andExpect(status().isNoContent());
        outbox.dispatch();
        mvc.perform(get(shop + "/orders/" + orderId).session(buyer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PAID")).andExpect(jsonPath("$.amount").value(2400));
        mvc.perform(get(shop + "/orders/" + orderId + "/fulfillment").session(buyer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.kind").value("GOODS_RECEIPT")).andExpect(jsonPath("$.payload.quantity").value(2));
        mvc.perform(get(shop + "/me").session(buyer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.orders[0].orderId").value(orderId))
            .andExpect(jsonPath("$.orders[0].title").value("Goods"));
        mvc.perform(get("/api/sites/cinema/me").session(buyer)).andExpect(status().isNotFound());
        mvc.perform(get("/api/sites/cinema/orders/" + orderId + "/fulfillment").session(buyer)).andExpect(status().isNotFound());
        mvc.perform(get(manage + "/orders").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value(orderId)).andExpect(jsonPath("$[0].username").value(username))
            .andExpect(jsonPath("$[0].orderedAt").isString()).andExpect(jsonPath("$[0].paidAt").isString())
            .andExpect(jsonPath("$[0].paymentMethod").value("NAVER_PAY"));
        sql.update("UPDATE sale_item SET status='REMOVED' WHERE id=?::uuid", item);
        mvc.perform(get(manage + "/overview").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.failedCount").value(0)).andExpect(jsonPath("$.itemCount").value(0))
            .andExpect(jsonPath("$.activeItemCount").value(0)).andExpect(jsonPath("$.paidCount").value(1))
            .andExpect(jsonPath("$.revenue").value(2400));
        mvc.perform(get(cinemaAdmin + "/orders").session(admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '" + orderId + "')]").isEmpty());
    }

    private com.fasterxml.jackson.databind.JsonNode submit(MockHttpSession session, String path, Object body, int expectedStatus)
            throws Exception {
        var result = mvc.perform(post(path).session(session).header("X-CSRF-TOKEN", csrf(session))
            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
            .content(json.writeValueAsString(body))).andReturn();
        assertThat(result.getResponse().getStatus())
            .as("POST %s: %s", path, result.getResponse().getContentAsString()).isEqualTo(expectedStatus);
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private void changeStatus(MockHttpSession admin,String path,boolean suspended) throws Exception {
        mvc.perform(patch(path).session(admin).header("X-CSRF-TOKEN",csrf(admin)).contentType("application/json")
            .content(json.writeValueAsString(Map.of("suspended",suspended)))).andExpect(status().isNoContent());
    }
}
