package com.ticketing.adapter.mock;

import com.ticketing.core.domain.Sales.Payment;
import com.ticketing.core.port.PaymentPort;

public final class MockPaymentAdapter implements PaymentPort {
    @Override public Payment decide(Request request) { return request.mockResult(); }
}
