package com.ticketing.adapter.web;

import com.ticketing.adapter.web.ProductManagementService.Create;
import com.ticketing.adapter.web.ProductManagementService.Edit;
import com.ticketing.adapter.web.ProductManagementService.Stock;
import com.ticketing.core.domain.Reply;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/sites/{siteId}")
public class ProductManagementController {
    private final ProductManagementService products;

    public ProductManagementController(ProductManagementService products) {
        this.products = products;
    }

    @GetMapping("/events/{eventId}/items")
    public Object items(@PathVariable UUID siteId, @PathVariable UUID eventId, @RequestParam(required=false) String status) {
        return products.items(siteId, eventId, status);
    }

    @GetMapping("/items/{id}")
    public Object item(@PathVariable UUID siteId, @PathVariable UUID id) {
        return products.item(siteId, id);
    }

    @PostMapping("/events/{eventId}/items")
    public ResponseEntity<?> create(@PathVariable UUID siteId, @PathVariable UUID eventId, @RequestBody Create input,
                                    @RequestHeader(value="Idempotency-Key", required=false) String key, Principal actor) {
        return SalesController.response(products.create(siteId, eventId, input, key, actor.getName()));
    }

    @PatchMapping("/items/{id}")
    public ResponseEntity<?> edit(@PathVariable UUID siteId, @PathVariable UUID id, @RequestBody Edit input) {
        return SalesController.response(products.edit(siteId, id, input));
    }

    @DeleteMapping("/items/{id}")
    public ResponseEntity<?> remove(@PathVariable UUID siteId, @PathVariable UUID id,
                                    @RequestHeader(value="If-Match", required=false) String match) {
        Long version = match != null && match.matches("(?:[0-9]{1,18}|\"[0-9]{1,18}\")")
            ? Long.valueOf(match.replace("\"", "")) : null;
        Reply result = products.remove(siteId, id, version);
        return result.status() == 204 ? ResponseEntity.noContent().build() : SalesController.response(result);
    }

    @PutMapping("/items/{id}/inventory")
    public ResponseEntity<?> stock(@PathVariable UUID siteId, @PathVariable UUID id, @RequestBody Stock input,
                                   @RequestHeader(value="Idempotency-Key", required=false) String key, Principal actor) {
        return SalesController.response(products.stock(siteId, id, input, key, actor.getName()));
    }
}
