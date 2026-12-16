package com.ticketing.demo.goods;

import com.ticketing.core.domain.Sales.Fulfillment;
import com.ticketing.core.domain.Sales.OrderConfirmed;
import com.ticketing.core.port.FulfillmentPort;

public final class GoodsFulfillmentAdapter implements FulfillmentPort {
    @Override public String domainKey() { return "goods"; }
    @Override public Fulfillment fulfill(OrderConfirmed event) {
        return new Fulfillment("GOODS_RECEIPT", "G-" + event.orderId(), event);
    }
}
