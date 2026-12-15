package com.ticketing.core.port;

import com.ticketing.core.domain.Sales.Fulfillment;

public interface FulfillmentStorePort {
    void save(Fulfillment result);
}
