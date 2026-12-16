package com.ticketing.demo.cinema;

import com.ticketing.core.domain.Sales.Fulfillment;
import com.ticketing.core.domain.Sales.OrderConfirmed;
import com.ticketing.core.port.FulfillmentPort;

public final class CinemaFulfillmentAdapter implements FulfillmentPort {
    @Override public String domainKey() { return "cinema"; }
    @Override public Fulfillment fulfill(OrderConfirmed event) {
        return new Fulfillment("MOVIE_TICKET", "C-" + event.orderId(), event);
    }
}
