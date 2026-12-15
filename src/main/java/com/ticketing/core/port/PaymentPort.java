package com.ticketing.core.port;
import com.ticketing.core.domain.Sales.Payment;

public interface PaymentPort {
    Payment decide(Payment selection);
}
