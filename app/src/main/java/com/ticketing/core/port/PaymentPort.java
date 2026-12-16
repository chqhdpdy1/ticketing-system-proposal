package com.ticketing.core.port;

import com.ticketing.core.domain.Sales.Payment;
import com.ticketing.core.domain.Sales.PaymentMethod;
import java.util.UUID;

public interface PaymentPort {
    // The order and price come from the locked order. Only the demo adapter uses mockResult.
    record Request(UUID orderId, long amount, PaymentMethod method, Payment mockResult) {}

    Payment decide(Request request);
}
