package com.ticketing.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.adapter.mock.MockPaymentAdapter;
import com.ticketing.adapter.persistence.PostgresOutboxAdapter;
import com.ticketing.adapter.persistence.PostgresManagedInventory;
import com.ticketing.adapter.persistence.PostgresSalesAdapter;
import com.ticketing.adapter.redis.RedisQueueAdapter;
import com.ticketing.core.application.*;
import com.ticketing.core.port.*;
import com.ticketing.demo.cinema.CinemaFulfillmentAdapter;
import com.ticketing.demo.goods.GoodsFulfillmentAdapter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.stream.Collectors;

@EnableScheduling
@SpringBootApplication(scanBasePackages = "com.ticketing")
public class TicketingApplication {
    public static void main(String[] args) { SpringApplication.run(TicketingApplication.class, args); }

    @Bean PostgresSalesAdapter sales(JdbcTemplate sql, TransactionTemplate tx, ObjectMapper json) {
        return new PostgresSalesAdapter(sql, tx, json);
    }

    @Bean PostgresOutboxAdapter outbox(JdbcTemplate sql, PostgresSalesAdapter sales) {
        return new PostgresOutboxAdapter(sql, sales);
    }

    @Bean QueuePort queue(StringRedisTemplate redis) { return new RedisQueueAdapter(redis); }
    @Bean PaymentPort payment() { return new MockPaymentAdapter(); }
    @Bean ManagedInventoryPort managedInventory(JdbcTemplate sql, PostgresSalesAdapter sales) {
        return new PostgresManagedInventory(sql, sales);
    }
    @Bean InventoryService inventoryService(SalesStorePort sales, ManagedInventoryPort stock) {
        return new InventoryService(sales, stock);
    }
    @Bean FulfillmentPort cinema() { return new CinemaFulfillmentAdapter(); }
    @Bean FulfillmentPort goods() { return new GoodsFulfillmentAdapter(); }

    @Bean CatalogService catalog(SalesStorePort sales, List<FulfillmentPort> adapters) {
        return new CatalogService(sales, adapters.stream().map(FulfillmentPort::domainKey).collect(Collectors.toSet()));
    }

    @Bean HoldService holds(SalesStorePort sales, QueuePort queue, @Value("${ticketing.hold-seconds}") int seconds) {
        return new HoldService(sales, queue, seconds);
    }

    @Bean OrderService orders(SalesStorePort sales, PaymentPort payment) { return new OrderService(sales, payment); }
    @Bean QueueService queues(SalesStorePort sales, QueuePort queue) { return new QueueService(sales, queue); }

    @Bean FulfillmentQueryService fulfillment(SalesStorePort sales) { return new FulfillmentQueryService(sales); }

    @Bean OutboxDispatcher dispatcher(PostgresOutboxAdapter store, List<FulfillmentPort> adapters) {
        return new OutboxDispatcher(store, store, adapters);
    }
}
