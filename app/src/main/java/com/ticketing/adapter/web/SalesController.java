package com.ticketing.adapter.web;

import com.ticketing.core.application.*;
import com.ticketing.core.domain.Reply;
import com.ticketing.core.domain.Sales.EventInput;
import com.ticketing.core.domain.Sales.Payment;
import com.ticketing.core.domain.Sales.PaymentMethod;
import com.ticketing.bootstrap.InstalledSite;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class SalesController {
    public record HoldInput(UUID saleItemId, Integer quantity) {}
    public record OrderInput(UUID holdId) {}
    public record PayInput(Payment mockResult, PaymentMethod paymentMethod) {}

    private final CatalogService catalog;
    private final QueueService queue;
    private final HoldService holds;
    private final OrderService orders;
    private final FulfillmentQueryService fulfillment;
    private final SiteOperations operations;
    private final SiteAccess access;
    private final StorefrontCatalog storefront;
    private final PurchaseScope scope;
    private final InstalledSite installed;

    public SalesController(CatalogService catalog, QueueService queue, HoldService holds, OrderService orders,
                           FulfillmentQueryService fulfillment, SiteOperations operations, SiteAccess access,
                           StorefrontCatalog storefront, PurchaseScope scope, InstalledSite installed) {
        this.catalog = catalog;
        this.queue = queue;
        this.holds = holds;
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.operations = operations;
        this.access = access;
        this.storefront = storefront;
        this.scope = scope;
        this.installed = installed;
    }

    @GetMapping("/me")
    Map<String, Object> me(Authentication auth, CsrfToken token) {
        boolean owner = auth != null && access.managesPlatform(auth.getName());
        return Map.of("username", auth == null ? "" : auth.getName(),
                      "admin", auth != null && access.operatesSite(auth.getName()),
                      "platformAdmin", !installed.active() && owner, "siteOwner", installed.active() && owner,
                      "installedSite", installed.slug(),
                      "csrfToken", token.getToken(), "csrfHeader", token.getHeaderName());
    }

    @GetMapping("/events")
    Object events() { return storefront.legacyEvents(); }

    @GetMapping("/admin/events")
    Object adminEvents() { return operations.events(SiteAccess.CINEMA); }

    @GetMapping("/admin/events/{id}/items")
    ResponseEntity<?> adminItems(@PathVariable UUID id) {
        operations.requireEvent(SiteAccess.CINEMA, id);
        return response(catalog.items(id));
    }

    @PostMapping("/events")
    ResponseEntity<?> register(@RequestBody EventInput input) {
        access.require(SiteAccess.CINEMA);
        return response("cinema".equals(input.domainKey()) ? catalog.register(input) : Reply.invalid());
    }

    @GetMapping("/events/{id}/items")
    ResponseEntity<?> items(@PathVariable UUID id) {
        return response(storefront.allowsLegacySale(id, false) ? catalog.items(id) : Reply.missing());
    }

    @GetMapping("/sites/{slug}/events/{id}/items")
    ResponseEntity<?> siteItems(@PathVariable String slug, @PathVariable UUID id) {
        return response(storefront.publishedEvent(slug, id) ? catalog.items(id) : Reply.missing());
    }

    @PostMapping({"/events/{id}/queue","/sites/{slug}/events/{id}/queue"})
    @Transactional
    ResponseEntity<?> join(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug) {
        UUID buyer = user(principal);
        UUID site = saleSite(slug,id);
        Reply result = queue.access(id, buyer, true);
        if (slug != null && result.status() == 200) scope.addCustomer(site,buyer);
        return response(result);
    }

    @GetMapping({"/events/{id}/queue/me","/sites/{slug}/events/{id}/queue/me"})
    @Transactional
    ResponseEntity<?> queueStatus(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug) {
        saleSite(slug,id);
        return response(queue.access(id, user(principal), false));
    }

    @PostMapping({"/events/{id}/holds","/sites/{slug}/events/{id}/holds"})
    @Transactional
    ResponseEntity<?> hold(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug, @RequestBody HoldInput input,
                          @RequestHeader(value="Idempotency-Key",required=false) String key,
                          @RequestHeader(value="X-Queue-Token",required=false) String token) {
        saleSite(slug,id);
        return response(holds.create(user(principal), id, input.saleItemId(), input.quantity(), key, token, slug));
    }

    @DeleteMapping({"/holds/{id}","/sites/{slug}/holds/{id}"})
    ResponseEntity<?> release(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug) {
        UUID buyer = user(principal);
        return response(scope.ownsHold(slug,id,buyer) ? holds.release(buyer,id) : Reply.missing());
    }

    @PostMapping({"/orders","/sites/{slug}/orders"})
    ResponseEntity<?> order(Principal principal, @PathVariable(required=false) String slug, @RequestBody OrderInput input,
                           @RequestHeader(value="Idempotency-Key",required=false) String key) {
        UUID buyer = user(principal);
        if (input.holdId() == null) return response(Reply.invalid());
        return response(scope.ownsHold(slug,input.holdId(),buyer) ? orders.create(buyer,input.holdId(),key,slug) : Reply.missing());
    }

    @PostMapping({"/orders/{id}/pay","/sites/{slug}/orders/{id}/pay"})
    ResponseEntity<?> pay(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug, @RequestBody PayInput input,
                         @RequestHeader(value="Idempotency-Key",required=false) String key) {
        UUID buyer = user(principal);
        return response(scope.ownsOrder(slug,id,buyer)
            ? orders.pay(buyer,id,input.mockResult(),input.paymentMethod(),key,slug) : Reply.missing());
    }

    @GetMapping({"/orders/{id}","/sites/{slug}/orders/{id}"})
    ResponseEntity<?> find(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug) {
        UUID buyer = user(principal);
        return response(scope.ownsOrder(slug,id,buyer) ? orders.find(buyer,id) : Reply.missing());
    }

    @GetMapping({"/orders/{id}/fulfillment","/sites/{slug}/orders/{id}/fulfillment"})
    ResponseEntity<?> fulfillment(Principal principal, @PathVariable UUID id, @PathVariable(required=false) String slug) {
        UUID buyer = user(principal);
        return response(scope.ownsOrder(slug,id,buyer) ? fulfillment.find(buyer,id) : Reply.missing());
    }

    private UUID saleSite(String slug, UUID eventId) {
        if (slug != null) return scope.saleSite(slug,eventId);
        if (!storefront.allowsLegacySale(eventId,true)) throw SiteAccess.missing();
        return null;
    }

    @PostMapping("/admin/outbox/{id}/retry")
    ResponseEntity<?> retry(@PathVariable UUID id) {
        operations.retry(SiteAccess.CINEMA,id);
        return ResponseEntity.noContent().build();
    }

    private UUID user(Principal principal) {
        return UUID.nameUUIDFromBytes(principal.getName().getBytes(StandardCharsets.UTF_8));
    }

    static ResponseEntity<?> response(Reply reply) {
        if (reply.status() < 400) return ResponseEntity.status(reply.status()).body(reply.body());
        var body = new LinkedHashMap<>(reply.body());
        body.put("requestId", UUID.randomUUID().toString());
        return ResponseEntity.status(reply.status()).body(body);
    }
}
