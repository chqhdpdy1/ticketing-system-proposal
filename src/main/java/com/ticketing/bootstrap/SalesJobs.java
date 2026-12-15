package com.ticketing.bootstrap;

import com.ticketing.core.application.HoldService;
import com.ticketing.core.application.OutboxDispatcher;
import com.ticketing.core.application.QueueService;
import com.ticketing.core.port.SalesStorePort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ticketing.jobs-enabled", havingValue = "true", matchIfMissing = true)
public class SalesJobs {
    private final QueueService queue;
    private final HoldService holds;
    private final SalesStorePort sales;
    private final OutboxDispatcher outbox;

    public SalesJobs(QueueService queue, HoldService holds, SalesStorePort sales, OutboxDispatcher outbox) {
        this.queue = queue;
        this.holds = holds;
        this.sales = sales;
        this.outbox = outbox;
    }

    @Scheduled(fixedRate = 1000)
    void admit() { queue.tick(); }

    @Scheduled(fixedDelay = 1000)
    void expire() { sales.expired().forEach(holds::expire); }

    @Scheduled(fixedDelay = 1000)
    void issue() { outbox.dispatch(); }
}
