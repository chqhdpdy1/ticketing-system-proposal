package com.ticketing.core.port;

import com.ticketing.core.domain.Sales.Fulfillment;
import com.ticketing.core.domain.Sales.OrderConfirmed;

public interface FulfillmentPort {
    String domainKey();
    Fulfillment fulfill(OrderConfirmed event);
}
