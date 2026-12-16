package com.ticketing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.bootstrap.TicketingApplication;
import com.ticketing.core.application.HoldService;
import com.ticketing.core.application.OrderService;
import com.ticketing.core.application.OutboxDispatcher;
import com.ticketing.core.application.QueueService;
import com.ticketing.core.port.FulfillmentStorePort;
import com.ticketing.core.port.OutboxStorePort;
import com.ticketing.core.port.PaymentPort;
import com.ticketing.core.port.QueuePort;
import com.ticketing.core.port.SalesStorePort;
import com.ticketing.core.domain.Sales.Fulfillment;
import com.ticketing.core.domain.Sales.Payment;
import com.ticketing.core.domain.Sales.PaymentMethod;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(classes = TicketingApplication.class, properties = "ticketing.jobs-enabled=false")
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SalesAcceptanceTest {
    private static final UUID CINEMA = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID GOODS = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final UUID SEAT = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID ITEM = UUID.fromString("20000000-0000-0000-0000-000000000101");

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry config) {
        if (System.getenv("JDBC_URL") != null) return;
        var db = new PostgreSQLContainer<>("postgres:17");
        var redis = new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);
        db.start();
        redis.start();
        config.add("spring.datasource.url", db::getJdbcUrl);
        config.add("spring.datasource.username", db::getUsername);
        config.add("spring.datasource.password", db::getPassword);
        config.add("spring.data.redis.host", redis::getHost);
        config.add("spring.data.redis.port", redis::getFirstMappedPort);
    }

    @Autowired JdbcTemplate sql;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired HoldService holds;
    @Autowired QueueService queues;
    @Autowired QueuePort queue;
    @Autowired SalesStorePort sales;
    @Autowired OutboxStorePort outbox;
    @Autowired FulfillmentStorePort results;
    @Autowired OutboxDispatcher dispatch;
    @Autowired StringRedisTemplate redis;

    record Login(MockHttpSession session, String csrf) {}
    private Map<String, Object> goodsPublication;
    private Map<String, Object> cinemaWindow;

    @BeforeEach
    void reset() {
        // Tests may run after the seeded screening's local showtime.
        cinemaWindow = sql.queryForMap("""
            SELECT e.open_at,e.close_at,s.starts_at,s.sale_closed FROM sales_event e
            JOIN screening s ON s.event_id=e.id WHERE e.id=?
            """, CINEMA);
        sql.update("""
            UPDATE sales_event SET open_at=statement_timestamp()-interval '1 day',
                close_at=statement_timestamp()+interval '2 days' WHERE id=?
            """, CINEMA);
        sql.update("UPDATE screening SET starts_at=statement_timestamp()+interval '1 day',sale_closed=false WHERE event_id=?", CINEMA);
        goodsPublication = sql.queryForMap("SELECT publication_state,published_name,published_description FROM site WHERE slug='goods'");
        sql.update("UPDATE site SET publication_state='PUBLISHED',published_name=name,published_description=description WHERE slug='goods'");
        sql.execute("TRUNCATE fulfillment,outbox_event,orders,hold,idempotency_request");
        sql.update("UPDATE inventory SET held_qty=0,sold_qty=0");
        sql.update("UPDATE sales_event SET queue_epoch=queue_epoch+1");
        for (var e : sales.events()) queue.initialize(e.id(), e.queueEpoch());
    }

    @AfterEach
    void reconcileLedger() {
        sql.update("UPDATE screening SET starts_at=?,sale_closed=? WHERE event_id=?",
            cinemaWindow.get("starts_at"), cinemaWindow.get("sale_closed"), CINEMA);
        sql.update("UPDATE sales_event SET open_at=?,close_at=? WHERE id=?",
            cinemaWindow.get("open_at"), cinemaWindow.get("close_at"), CINEMA);
        sql.update("UPDATE site SET publication_state=?,published_name=?,published_description=? WHERE slug='goods'",
            goodsPublication.get("publication_state"), goodsPublication.get("published_name"), goodsPublication.get("published_description"));
        assertThat(sql.queryForObject("""
            SELECT count(*) FROM inventory i
            WHERE held_qty <> (SELECT COALESCE(sum(quantity),0) FROM hold h WHERE h.sale_item_id=i.sale_item_id AND status='ACTIVE')
               OR sold_qty <> (SELECT COALESCE(sum(quantity),0) FROM hold h JOIN orders o ON h.id=o.hold_id
                               WHERE h.sale_item_id=i.sale_item_id AND o.status='PAID')
            """, Integer.class)).isZero();
    }

    @Test @Order(1)
    void stage1CatalogAndDatabaseConstraints() throws Exception {
        var buyer = login("buyer1");
        assertThat(get(buyer, "/api/events").getResponse().getStatus()).isEqualTo(200);
        assertThat(body(get(buyer, "/api/events/" + CINEMA + "/items")).get("items").size()).isEqualTo(18);
        assertThat(body(get(buyer, "/api/events/" + GOODS + "/items")).get("items").get(0).get("availableQty").asInt()).isEqualTo(100);
        sql.update("UPDATE site SET publication_state='DRAFT' WHERE slug='goods'");
        assertThat(get(buyer, "/api/events/" + GOODS + "/items").getResponse().getStatus()).isEqualTo(404);
        assertThat(get(buyer, "/api/sites/goods/catalog").getResponse().getStatus()).isEqualTo(404);
        assertThat(post(buyer, "/api/events/" + GOODS + "/queue", "{}", null, null).getResponse().getStatus()).isEqualTo(404);
    }

    @Test @Order(2)
    void guestCanBrowseTheDefaultCatalogButCannotReserve() throws Exception {
        var cinema = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/storefront/cinema")).andReturn();
        assertThat(cinema.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(cinema).get("movies").get(0).get("slug").asText()).isEqualTo("starlight");
        assertThat(body(cinema).get("sessions").size()).isGreaterThan(20);
        var goods = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/storefront/goods")).andReturn();
        assertThat(goods.getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(MockMvcRequestBuilders.get("/")).andReturn().getResponse().getRedirectedUrl()).isEqualTo("/cinema");
        assertThat(mvc.perform(MockMvcRequestBuilders.get("/goods")).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(MockMvcRequestBuilders.get("/admin")).andReturn().getResponse().getForwardedUrl()).isEqualTo("/index.html");
        assertThat(mvc.perform(MockMvcRequestBuilders.get("/api/admin/events")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(get(login("buyer1"), "/api/admin/events").getResponse().getStatus()).isEqualTo(403);
        var operator = login("admin");
        assertThat(get(operator, "/api/admin/events").getResponse().getStatus()).isEqualTo(200);
        var sites = body(get(operator, "/api/admin/sites"));
        assertThat(sites.size()).isEqualTo(1);
        String scope = "/api/admin/sites/" + sites.get(0).get("id").asText();
        assertThat(get(operator, scope + "/orders").getResponse().getStatus()).isEqualTo(200);
        assertThat(get(operator, scope + "/audit").getResponse().getStatus()).isEqualTo(200);
        assertThat(get(operator, "/api/admin/sites/00000000-0000-0000-0000-000000000002/orders")
            .getResponse().getStatus()).isEqualTo(404);
        var reserve = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/api/events/" + GOODS + "/holds").contentType("application/json")
            .content(holdBody(ITEM, 2))).andReturn();
        assertThat(reserve.getResponse().getStatus()).isEqualTo(401);
    }

    @Test @Order(2)
    void t01t02ConcurrentSeatAndGoods() throws Exception {
        String[] seatLeases = leases(CINEMA, 50);
        String[] itemLeases = leases(GOODS, 50);
        var seatReplies = concurrent(50, i -> holds.create(user(i), CINEMA, SEAT, 1, "seat", seatLeases[i - 1]));
        assertThat(seatReplies).filteredOn(reply -> reply.status() == 201).hasSize(1);
        var itemReplies = concurrent(50, i -> holds.create(user(i), GOODS, ITEM, 2, "goods", itemLeases[i - 1]));
        assertThat(itemReplies).allMatch(reply -> reply.status() == 201);
        assertThat(holds.create(user(1), GOODS, ITEM, 1, "extra", itemLeases[0]).status()).isEqualTo(409);
        assertThat(quantity(SEAT,"held_qty")).isEqualTo(1);
        assertThat(quantity(ITEM,"held_qty")).isEqualTo(100);

        for (int i = 0; i < seatReplies.size(); i++) {
            var reply = seatReplies.get(i);
            if (reply.status() != 201) continue;
            Login winner = login("buyer" + (i + 1));
            UUID order = order(winner, (UUID)reply.body().get("holdId"), "last-seat-order");
            assertThat(body(pay(winner,order,"APPROVED","last-seat-payment")).get("status").asText()).isEqualTo("PAID");
        }
        assertThat(quantity(SEAT,"held_qty")).isZero();
        assertThat(quantity(SEAT,"sold_qty")).isEqualTo(1);
    }

    @Test @Order(3)
    void releaseAndScheduledExpiryRestoreQuantity() throws Exception {
        var buyer = login("buyer1");
        UUID hold = reserve(buyer, GOODS, ITEM, 2);
        assertThat(mvc.perform(delete("/api/holds/" + hold).session(buyer.session).header("X-CSRF-TOKEN",buyer.csrf))
            .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(quantity(ITEM,"held_qty")).isZero();
        var second = reserve(buyer, GOODS, ITEM, 2);
        sql.update("UPDATE hold SET expires_at=clock_timestamp() WHERE id=?", second);
        holds.expire(second);
        holds.expire(second);
        assertThat(quantity(ITEM,"held_qty")).isZero();
    }

    @Test @Order(4)
    void t03t04WaitForInventoryLockPastHoldExpiry() throws Exception {
        Login buyer = login("buyer1");
        UUID hold = reserve(buyer, CINEMA, SEAT, 1);
        UUID order = order(buyer, hold, "order");
        sql.update("UPDATE hold SET expires_at=clock_timestamp()+interval '2 seconds' WHERE id=?", hold);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var pending = sales.transaction(() -> {
                sales.lockInventory(SEAT);
                Future<MvcResult> pay = executor.submit(() -> pay(buyer, order, "APPROVED", "pay"));
                executor.submit(() -> holds.expire(hold));
                sql.execute("SELECT pg_sleep(2.2)");
                return pay;
            });
            var payment = pending.get(10, TimeUnit.SECONDS);
            assertThat(payment.getResponse().getStatus()).isIn(200,409);
            assertThat(sales.order(order).status().name()).isEqualTo("EXPIRED");
            assertThat(quantity(SEAT,"held_qty")).isZero();
            assertThat(quantity(SEAT,"sold_qty")).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test @Order(5)
    void t05t06ConcurrentRetriesAndOrderUniqueness() throws Exception {
        Login buyer = login("buyer1");
        String token = lease(buyer, GOODS);
        String input = holdBody(ITEM, 2);
        var replies = concurrent(20, i -> post(buyer, "/api/events/" + GOODS + "/holds", input, "same", token));
        assertThat(replies).allMatch(result -> result.getResponse().getStatus() == 201);
        UUID hold = id(replies.get(0), "holdId");
        for (var result : replies) assertThat(id(result,"holdId")).isEqualTo(hold);
        assertThat(post(buyer,"/api/events/" + GOODS + "/holds",holdBody(ITEM,1),"same",token)
            .getResponse().getStatus()).isEqualTo(409);
        assertThat(post(buyer,"/api/events/" + GOODS + "/holds",input,"same",null).getResponse().getStatus()).isEqualTo(201);
        var orderIds = concurrent(20, i -> order(buyer, hold, i <= 10 ? "order" : "order" + i));
        assertThat(orderIds).containsOnly(orderIds.get(0));
        assertThat(quantity(ITEM,"held_qty")).isEqualTo(2);
    }

    @Test @Order(6)
    void t10RejectClientPriceAndSettleSnapshot() throws Exception {
        Login buyer = login("buyer1");
        UUID hold = reserve(buyer, GOODS, ITEM, 2);
        UUID order = order(buyer, hold, "order");
        assertThat(post(buyer,"/api/orders/" + order + "/pay","{\"mockResult\":\"APPROVED\",\"amount\":1}","price",null)
            .getResponse().getStatus()).isEqualTo(400);
        assertThat(body(pay(buyer, order, "APPROVED", "pay")).get("status").asText()).isEqualTo("PAID");
        assertThat(sales.order(order).amount()).isEqualTo(36000);
        assertThat(body(pay(buyer, order, "DECLINED", "new-key")).get("status").asText()).isEqualTo("PAID");
    }

    @Test @Order(7)
    void t08QueueOrderEpochAndOwnership() throws Exception {
        Login first = login("buyer1");
        Login other = login("buyer2");
        join(first, CINEMA);
        join(other, CINEMA);
        assertThat(body(queueStatus(first,CINEMA)).get("position").asInt()).isEqualTo(1);
        assertThat(body(queueStatus(other,CINEMA)).get("position").asInt()).isEqualTo(2);
        queues.tick();
        String token = body(queueStatus(first,CINEMA)).get("leaseToken").asText();
        assertThat(holds.create(user(2), CINEMA, SEAT, 1, "wrong-user", token).status()).isEqualTo(409);
        assertThat(holds.create(user(1), GOODS, ITEM, 1, "wrong-event", token).status()).isEqualTo(409);
        var hold = holds.create(user(1), CINEMA, SEAT, 1, "valid", token);
        UUID order = order(first, (UUID) hold.body().get("holdId"), "owner-order");
        assertThat(get(other,"/api/orders/" + order).getResponse().getStatus()).isEqualTo(404);
        sales.incrementEpoch(CINEMA);
        queue.initialize(CINEMA,sales.event(CINEMA).queueEpoch());
        assertThat(holds.create(user(1), CINEMA, SEAT, 1, "old-epoch", token).status()).isEqualTo(409);
    }

    @Test @Order(8)
    void lostQueueNamespaceRequiresANewLease() {
        var event = sales.event(CINEMA);
        queue.join(CINEMA, event.queueEpoch(), user(1));
        queue.admit(CINEMA, event.queueEpoch());
        String oldToken = queue.status(CINEMA, event.queueEpoch(), user(1)).leaseToken();
        assertThat(oldToken).isNotBlank();
        redis.delete("sales:{" + CINEMA + "}:" + event.queueEpoch() + ":ready");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            holds.create(user(1), CINEMA, SEAT, 1, "old", oldToken))
            .isInstanceOf(QueuePort.Unavailable.class);
        queues.tick();
        long epoch = sales.event(CINEMA).queueEpoch();
        assertThat(epoch).isEqualTo(event.queueEpoch() + 1);
        assertThat(holds.create(user(1), CINEMA, SEAT, 1, "old", oldToken).status()).isEqualTo(409);
        assertThat(queue.join(CINEMA, epoch, user(1)).position()).isEqualTo(1);
    }

    @Test @Order(9)
    void t09RedisUnavailableDoesNotBlockPayment() throws Exception {
        Login buyer = login("buyer1");
        UUID hold = reserve(buyer, GOODS, ITEM, 2);
        UUID order = order(buyer, hold, "order");
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) connection ->
            connection.execute("CLIENT", bytes("PAUSE"), bytes("2500"), bytes("ALL")));
        try {
            assertThat(post(buyer, "/api/events/" + GOODS + "/holds", holdBody(ITEM, 2), "new", "token")
                .getResponse().getStatus()).isEqualTo(503);
            assertThat(body(pay(buyer,order,"APPROVED","pay")).get("status").asText()).isEqualTo("PAID");
        } finally {
            Thread.sleep(Duration.ofMillis(2500).toMillis());
        }
    }

    @Test @Order(10)
    void t07InterruptedFulfillmentRollsBackAndCanRetry() throws Exception {
        Login buyer = login("buyer1");
        UUID order = order(buyer, reserve(buyer, GOODS, ITEM, 2), "order");
        pay(buyer, order, "APPROVED", "pay");
        for (int i = 0; i < 5; i++) {
            sql.execute("UPDATE outbox_event SET next_attempt_at=clock_timestamp()");
            assertThat(outbox.dispatchNext(event -> {
                results.save(new Fulfillment("GOODS_RECEIPT", "temp", event));
                throw new IllegalStateException("Injected failure before commit");
            })).isTrue();
        }
        assertThat(sales.fulfillment(order)).isNull();
        assertThat(sales.fulfillmentStatus(order)).isEqualTo("FAILED");
        UUID event = sql.queryForObject("SELECT id FROM outbox_event",UUID.class);
        assertThat(outbox.retry(event)).isTrue();
        dispatch.dispatch();
        dispatch.dispatch();
        assertThat(sales.fulfillment(order).kind()).isEqualTo("GOODS_RECEIPT");
        assertThat(sql.queryForObject("SELECT count(*) FROM fulfillment", Integer.class)).isEqualTo(1);
        assertThat(quantity(ITEM,"sold_qty")).isEqualTo(2);
    }

    @Test @Order(11)
    void t12BothDemosUseSameApi() throws Exception {
        Login buyer = login("buyer1");
        for (var demo : List.of(new Object[]{CINEMA,SEAT,1,"MOVIE_TICKET"}, new Object[]{GOODS,ITEM,2,"GOODS_RECEIPT"})) {
            UUID order = order(buyer,reserve(buyer,(UUID)demo[0],(UUID)demo[1],(int)demo[2]), String.valueOf(demo[0]));
            pay(buyer,order,"APPROVED",String.valueOf(demo[0]));
            assertThat(get(buyer,"/api/orders/" + order + "/fulfillment").getResponse().getStatus()).isEqualTo(202);
            dispatch.dispatch();
            var response = body(get(buyer,"/api/orders/" + order + "/fulfillment"));
            assertThat(response.get("kind").asText()).isEqualTo(demo[3]);
            assertThat(response.get("payload").get("quantity").asInt()).isEqualTo((int)demo[2]);
        }
    }

    private String[] leases(UUID event, int count) throws Exception {
        long epoch = sales.event(event).queueEpoch();
        for (int i=1; i<=count; i++) queue.join(event,epoch,user(i));
        for (int i=1; i<=count; i+=20) {
            if (i > 1) Thread.sleep(1050);
            queue.admit(event,epoch);
            int firstWaiting = i + 20;
            if (firstWaiting <= count) {
                assertThat(queue.status(event, epoch, user(firstWaiting - 1)).status()).isEqualTo("ADMITTED");
                assertThat(queue.status(event, epoch, user(firstWaiting)).status()).isEqualTo("WAITING");
            }
        }
        return IntStream.rangeClosed(1,count).mapToObj(i -> queue.status(event,epoch,user(i)).leaseToken()).toArray(String[]::new);
    }

    private String lease(Login buyer, UUID event) throws Exception {
        join(buyer,event);
        queues.tick();
        return body(queueStatus(buyer,event)).get("leaseToken").asText();
    }

    private void join(Login buyer, UUID event) throws Exception {
        assertThat(post(buyer,"/api/events/" + event + "/queue",null,null,null).getResponse().getStatus()).isEqualTo(200);
    }

    private MvcResult queueStatus(Login buyer, UUID event) throws Exception { return get(buyer,"/api/events/" + event + "/queue/me"); }

    private UUID reserve(Login buyer, UUID event, UUID item, int qty) throws Exception {
        String token = lease(buyer,event);
        var result = post(buyer,"/api/events/" + event + "/holds",holdBody(item,qty),UUID.randomUUID().toString(),token);
        assertThat(result.getResponse().getStatus()).withFailMessage(result.getResponse().getContentAsString()).isEqualTo(201);
        return id(result,"holdId");
    }

    private String holdBody(UUID item, int qty) throws Exception {
        return json.writeValueAsString(Map.of("saleItemId",item,"quantity",qty));
    }

    private UUID order(Login buyer, UUID hold, String key) throws Exception {
        return id(post(buyer,"/api/orders",json.writeValueAsString(Map.of("holdId",hold)),key,null),"orderId");
    }

    private MvcResult pay(Login buyer, UUID order, String result, String key) throws Exception {
        return post(buyer,"/api/orders/" + order + "/pay",json.writeValueAsString(Map.of("mockResult",result)),key,null);
    }

    @Test @Order(12)
    void productLifecycleProtectsCommittedStockAndPreservesExistingHold() throws Exception {
        var admin = login("admin");
        var buyer = login("buyer1");
        UUID site = sql.queryForObject("SELECT site_id FROM sales_event WHERE id=?", UUID.class, CINEMA);
        String base = "/api/admin/sites/" + site;
        String collection = base + "/events/" + CINEMA + "/items";
        String key = UUID.randomUUID().toString();
        String input = json.writeValueAsString(Map.of("externalRef",key,"name","Test seat","totalQty",1,
                "unitPrice",1000,"maxPerOrder",1));
        var created = post(admin,collection,input,key,null);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        UUID product = id(created,"id");
        String path = base + "/items/" + product;
        assertThat(id(post(admin,collection,input,key,null),"id")).isEqualTo(product);
        assertThat(body(created).get("status").asText()).isEqualTo("PAUSED");
        var activate = MockMvcRequestBuilders.patch(path).session(admin.session)
                .header("X-CSRF-TOKEN",admin.csrf).contentType("application/json").content("{\"version\":0,\"status\":\"ACTIVE\"}");
        assertThat(mvc.perform(activate).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mvc.perform(activate).andReturn().getResponse().getStatus()).isEqualTo(409);
        UUID hold = reserve(buyer,CINEMA,product,1);
        var shrink = MockMvcRequestBuilders.put(path + "/inventory").session(admin.session)
                .header("X-CSRF-TOKEN",admin.csrf).header("Idempotency-Key",key)
                .contentType("application/json").content("{\"totalQty\":0,\"version\":0,\"reason\":\"test\"}");
        var conflict = mvc.perform(shrink).andReturn();
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(conflict).get("minimumTotal").asInt()).isEqualTo(1);
        var adjust = MockMvcRequestBuilders.put(path + "/inventory").session(admin.session)
            .header("X-CSRF-TOKEN",admin.csrf).header("Idempotency-Key","adjust-" + key)
            .contentType("application/json").content("{\"totalQty\":1,\"version\":0,\"reason\":\"counted seat\"}");
        var adjusted = mvc.perform(adjust).andReturn();
        assertThat(adjusted.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(adjusted).get("inventoryVersion").asLong()).isEqualTo(1);
        assertThat(body(mvc.perform(adjust).andReturn())).isEqualTo(body(adjusted));
        assertThat(sql.queryForObject("SELECT count(*) FROM admin_audit WHERE action='INVENTORY_ADJUST' AND target_id=?",
            Integer.class, product)).isEqualTo(1);
        var remove = MockMvcRequestBuilders.delete(path).session(admin.session)
                .header("X-CSRF-TOKEN",admin.csrf).header("If-Match","\"1\"");
        assertThat(mvc.perform(remove).andReturn().getResponse().getStatus()).isEqualTo(204);
        assertThat(body(get(buyer,"/api/events/"+CINEMA+"/items")).toString()).doesNotContain(product.toString());
        var refused = post(buyer,"/api/events/"+CINEMA+"/holds",holdBody(product,1),UUID.randomUUID().toString(),lease(buyer,CINEMA));
        assertThat(refused.getResponse().getStatus()).isEqualTo(404);
        UUID order = order(buyer,hold,key);
        assertThat(body(pay(buyer,order,"APPROVED",key)).get("status").asText()).isEqualTo("PAID");
    }

    @Test @Order(13)
    void ticketHistoryRequiresTheBuyerAndKeepsTheOriginalPaymentMethod() throws Exception {
        String profile = "/api/sites/cinema/me";
        assertThat(mvc.perform(MockMvcRequestBuilders.get(profile)).andReturn().getResponse().getStatus()).isEqualTo(401);
        var buyer = login("buyer1");
        UUID order = order(buyer, reserve(buyer,CINEMA,SEAT,1), "cinema");
        String path = "/api/sites/cinema/orders/" + order + "/pay";
        String naver = json.writeValueAsString(Map.of("mockResult","APPROVED","paymentMethod","NAVER_PAY"));
        String card = json.writeValueAsString(Map.of("mockResult","APPROVED","paymentMethod","CARD"));
        for (Object invalid : List.of("UNKNOWN", 0)) {
            String request = json.writeValueAsString(Map.of("mockResult","APPROVED","paymentMethod",invalid));
            assertThat(post(buyer,path,request,"pay",null).getResponse().getStatus()).isEqualTo(400);
        }
        assertThat(post(buyer,path,naver,"pay",null).getResponse().getStatus()).isEqualTo(200);
        assertThat(post(buyer,path,naver,"pay",null).getResponse().getStatus()).isEqualTo(200);
        assertThat(post(buyer,path,card,"pay",null).getResponse().getStatus()).isEqualTo(409);
        assertThat(post(buyer,path,card,"different-key",null).getResponse().getStatus()).isEqualTo(200);
        var before = body(get(buyer,profile)).get("orders").get(0);
        assertThat(before.get("fulfillmentStatus").asText()).isEqualTo("PENDING");
        assertThat(before.get("code").isNull()).isTrue();
        dispatch.dispatch();

        var result = get(login("buyer1"),profile);
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        var account = body(result);
        assertThat(account.get("username").asText()).isEqualTo("buyer1");
        assertThat(account.get("templateKey").asText()).isEqualTo("cinema");
        assertThat(account.get("role").asText()).isEqualTo("BUYER");
        assertThat(account.get("joinedAt").isTextual()).isTrue();
        assertThat(account.get("orders").size()).isEqualTo(1);
        var ticket = account.get("orders").get(0);
        assertThat(ticket.get("orderId").asText()).isEqualTo(order.toString());
        assertThat(ticket.get("status").asText()).isEqualTo("PAID");
        assertThat(ticket.get("paymentMethod").asText()).isEqualTo("NAVER_PAY");
        assertThat(ticket.get("title").asText()).isEqualTo("별이 내리는 밤");
        assertThat(ticket.get("auditorium").asText()).isEqualTo("1관");
        assertThat(ticket.get("seatCode").asText()).isEqualTo("A1");
        assertThat(ticket.get("quantity").asInt()).isEqualTo(1);
        assertThat(ticket.get("amount").asLong()).isEqualTo(12000);
        assertThat(ticket.get("kind").asText()).isEqualTo("MOVIE_TICKET");
        assertThat(ticket.get("fulfillmentStatus").asText()).isEqualTo("ISSUED");
        assertThat(ticket.get("code").asText()).isEqualTo(sales.fulfillment(order).code());
        for (String field : List.of("orderedAt", "paidAt", "issuedAt", "startsAt"))
            assertThat(ticket.get(field).isTextual()).as(field).isTrue();
        assertThat(body(get(login("buyer2"),profile)).get("orders").size()).isZero();
        var admin = body(get(login("admin"),profile));
        assertThat(admin.get("role").asText()).isEqualTo("ADMIN");
        assertThat(admin.get("orders").size()).isZero();
    }

    @Test @Order(14)
    void goodsHistorySupportsEveryMethodAndLegacyPurchasesWithinItsSite() throws Exception {
        var buyer = login("buyer1");
        String profile = "/api/sites/goods/me";
        UUID legacy = order(buyer, reserve(buyer,GOODS,ITEM,2), "old");
        pay(buyer,legacy,"APPROVED","old");
        dispatch.dispatch();
        sql.update("UPDATE orders SET ordered_at=NULL,paid_at=NULL WHERE id=?",legacy);
        var original = body(get(buyer,profile)).get("orders").get(0);
        assertThat(original.get("paymentMethod").isNull()).isTrue();
        assertThat(original.get("orderedAt").isNull()).isTrue();
        assertThat(original.get("kind").asText()).isEqualTo("GOODS_RECEIPT");
        assertThat(original.get("title").asText()).isEqualTo("캔버스 토트백");
        assertThat(original.get("quantity").asInt()).isEqualTo(2);
        assertThat(original.get("unitPrice").asLong()).isEqualTo(18000);
        assertThat(original.get("amount").asLong()).isEqualTo(36000);
        for (String method : List.of("CARD","NAVER_PAY","KAKAO_PAY","TOSS_PAY","ALIPAY","BANK_TRANSFER")) {
            UUID order = order(buyer, reserve(buyer,GOODS,ITEM,1), method);
            String path = "/api/sites/goods/orders/" + order + "/pay";
            String payload = json.writeValueAsString(Map.of("mockResult","DECLINED","paymentMethod",method));
            assertThat(post(buyer,path,payload,method,null).getResponse().getStatus()).isEqualTo(200);
            var latest = body(get(buyer,profile)).get("orders").get(0);
            assertThat(latest.get("paymentMethod").asText()).isEqualTo(method);
            assertThat(latest.get("status").asText()).isEqualTo("FAILED");
            assertThat(latest.get("paidAt").isNull()).isTrue();
            assertThat(latest.get("fulfillmentStatus").asText()).isEqualTo("NONE");
        }
        assertThat(body(get(buyer,"/api/sites/cinema/me")).get("orders").size()).isZero();
    }

    @Test @Order(15)
    void paymentAdapterReceivesLockedOrderPriceAndMethodOnlyOnce() throws Exception {
        var buyer = login("buyer1");
        UUID order = order(buyer, reserve(buyer,GOODS,ITEM,2), "goods");
        var requests = new ArrayList<PaymentPort.Request>();
        var service = new OrderService(sales, request -> {
            requests.add(request);
            return Payment.DECLINED;
        });
        for (String key : List.of("payment","payment","second-attempt")) {
            var response = service.pay(user(1),order,Payment.APPROVED,PaymentMethod.ALIPAY,key,"goods");
            assertThat(response.body().get("status").toString()).isEqualTo("FAILED");
        }
        assertThat(requests).containsExactly(new PaymentPort.Request(order,36000,PaymentMethod.ALIPAY,Payment.APPROVED));
        assertThat(quantity(ITEM,"sold_qty")).isZero();
    }

    @ParameterizedTest @Order(16)
    @ValueSource(strings = {"screening-start", "manual-close", "event-close"})
    void cutoffBlocksNewAdmissionsButKeepsExistingHoldsPayable(String reason) throws Exception {
        var buyer = login("buyer1");
        String[] tokens = leases(CINEMA, 2);
        var held = holds.create(user(1), CINEMA, SEAT, 1, "before", tokens[0]);
        assertThat(held.status()).isEqualTo(201);
        switch (reason) {
            case "screening-start" -> sql.update("UPDATE screening SET starts_at=statement_timestamp() WHERE event_id=?", CINEMA);
            case "manual-close" -> sql.update("UPDATE screening SET sale_closed=true WHERE event_id=?", CINEMA);
            case "event-close" -> sql.update("UPDATE sales_event SET close_at=statement_timestamp() WHERE id=?", CINEMA);
            default -> throw new AssertionError(reason);
        }
        var sessions = body(get(buyer, "/api/storefront/cinema")).get("sessions");
        assertThat(sessions).anyMatch(session -> CINEMA.toString().equals(session.path("eventId").asText())
            && session.path("open").isBoolean() && !session.get("open").asBoolean());
        assertThat(sales.openEvents()).noneMatch(event -> CINEMA.equals(event.id()));
        assertThat(queues.access(CINEMA, user(3), true).body()).containsEntry("code", "EVENT_CLOSED");
        UUID freeSeat = sql.queryForObject("SELECT id FROM sale_item WHERE event_id=? AND id<>? AND status='ACTIVE' LIMIT 1",
            UUID.class, CINEMA, SEAT);
        assertThat(holds.create(user(2), CINEMA, freeSeat, 1, "after", tokens[1]).body()).containsEntry("code", "EVENT_CLOSED");
        assertThat(quantity(freeSeat,"held_qty")).isZero();
        UUID order = order(buyer, (UUID)held.body().get("holdId"), "protected-hold");
        assertThat(body(pay(buyer,order,"APPROVED","protected-payment")).get("status").asText()).isEqualTo("PAID");
    }

    private Login login(String user) throws Exception {
        var before = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/me")).andReturn();
        var session = (MockHttpSession) before.getRequest().getSession(false);
        var login = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/login")
            .session(session).header("X-CSRF-TOKEN",body(before).get("csrfToken").asText())
            .param("username",user).param("password","ticketing-demo")).andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(204);
        var after = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/me").session(session)).andReturn();
        return new Login(session,body(after).get("csrfToken").asText());
    }

    private MvcResult get(Login buyer, String path) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).session(buyer.session)).andReturn();
    }

    private MvcResult post(Login buyer, String path, String payload, String key, String token) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
            .session(buyer.session).header("X-CSRF-TOKEN",buyer.csrf);
        if (payload != null) request.contentType("application/json").content(payload);
        if (key != null) request.header("Idempotency-Key",key);
        if (token != null) request.header("X-Queue-Token",token);
        return mvc.perform(request).andReturn();
    }

    private com.fasterxml.jackson.databind.JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private UUID id(MvcResult result, String field) throws Exception {
        var value = body(result).get(field);
        assertThat(value).withFailMessage(result.getResponse().getContentAsString()).isNotNull();
        return UUID.fromString(value.asText());
    }

    private int quantity(UUID item, String column) {
        return sql.queryForObject("SELECT " + column + " FROM inventory WHERE sale_item_id=?", Integer.class, item);
    }

    private static UUID user(int number) { return UUID.nameUUIDFromBytes(bytes("buyer" + number)); }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private interface Action<T> { T run(int index) throws Exception; }

    private <T> List<T> concurrent(int count, Action<T> action) throws Exception {
        var executor = Executors.newFixedThreadPool(count);
        var start = new CountDownLatch(1);
        try {
            var pending = new ArrayList<Future<T>>();
            for (int i=1; i<=count; i++) {
                int index = i;
                pending.add(executor.submit(() -> { start.await(); return action.run(index); }));
            }
            start.countDown();
            var results = new ArrayList<T>();
            for (var result : pending) results.add(result.get(15,TimeUnit.SECONDS));
            return results;
        } finally {
            executor.shutdownNow();
        }
    }
}
