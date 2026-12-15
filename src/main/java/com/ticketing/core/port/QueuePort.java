package com.ticketing.core.port;

import com.ticketing.core.domain.Sales.Lease;
import java.util.UUID;

public interface QueuePort {
    void initialize(UUID event, long epoch);
    Lease join(UUID event, long epoch, UUID user);
    Lease status(UUID event, long epoch, UUID user);
    boolean valid(UUID event, long epoch, UUID user, String token);
    void admit(UUID event, long epoch);
    class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) { super(cause); }
    }
}
