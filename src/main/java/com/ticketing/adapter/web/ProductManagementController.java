package com.ticketing.adapter.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.core.application.InventoryService;
import com.ticketing.core.domain.Reply;
import com.ticketing.core.port.ManagedInventoryPort;
import com.ticketing.core.port.SalesStorePort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@RestController
@RequestMapping("/api/admin/sites/{siteId}")
public class ProductManagementController {
    public record Create(String externalRef,String name,String description,Long unitPrice,Integer maxPerOrder,Integer totalQty) {}
    public record Edit(Long version,String name,String description,Long unitPrice,Integer maxPerOrder,String status) {}
    public record Stock(Long version,Integer totalQty,String reason) {}

    private final JdbcTemplate sql;
    private final SiteAccess access;
    private final SalesStorePort store;
    private final ObjectMapper json;
    private final ManagedInventoryPort products;
    private final InventoryService inventory;

    public ProductManagementController(JdbcTemplate sql, SiteAccess access, SalesStorePort store, ObjectMapper json,
                                       ManagedInventoryPort products, InventoryService inventory) {
        this.sql=sql;
        this.access=access;
        this.store=store;
        this.json=json;
        this.products=products;
        this.inventory=inventory;
    }

    @GetMapping("/events/{eventId}/items")
    public Object items(@PathVariable UUID siteId,@PathVariable UUID eventId,@RequestParam(required=false) String status) {
        access.require(siteId);
        domain(siteId,eventId);
        if (status != null && !List.of("ACTIVE","PAUSED","REMOVED").contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return Map.of("items", products.products(siteId, eventId, status));
    }

    @GetMapping("/items/{id}")
    public Object item(@PathVariable UUID siteId,@PathVariable UUID id) {
        access.require(siteId);
        return row(siteId,id,false);
    }

    @PostMapping("/events/{eventId}/items")
    @Transactional
    public ResponseEntity<?> create(@PathVariable UUID siteId,@PathVariable UUID eventId,@RequestBody Create input,
                                    @RequestHeader(value="Idempotency-Key",required=false) String key,Principal actor) {
        access.require(siteId);
        String domain=domain(siteId,eventId);
        if (!text(input.externalRef(),160) || !text(input.name(),160) || !validPrice(input.unitPrice(),input.maxPerOrder())
                || input.totalQty()==null || input.totalQty()<0 || !validDescription(input.description())
                || !validCapacity(domain,input.totalQty(),input.maxPerOrder())) return respond(Reply.invalid());
        return respond(once(actor,siteId,"create-product",eventId,key,input,() -> {
            UUID id=UUID.randomUUID();
            int inserted=sql.update("""
                INSERT INTO sale_item(id,event_id,external_ref,name,description,unit_price,max_per_order,status)
                VALUES(?,?,?,?,?,?,?,'PAUSED') ON CONFLICT(event_id,external_ref) DO NOTHING
                """,id,eventId,input.externalRef().strip(),input.name().strip(),input.description()==null?"":input.description(),
                    input.unitPrice(),input.maxPerOrder());
            if (inserted==0) return Reply.error(409,"DUPLICATE_REF","이 이벤트에서 이미 사용 중인 상품 코드입니다.");
            sql.update("INSERT INTO inventory(sale_item_id,total_qty) VALUES(?,?)",id,input.totalQty());
            if ("cinema".equals(domain)) {
                sql.update("INSERT INTO screening_seat(screening_id,seat_code,sale_item_id) SELECT id,?,? FROM screening WHERE event_id=?",
                        input.externalRef().strip(),id,eventId);
            }
            Map<String,Object> result=row(siteId,id,false);
            access.audit(siteId,"PRODUCT_CREATE",id,encode(result));
            return Reply.of(201,result);
        }));
    }

    @PatchMapping("/items/{id}")
    @Transactional
    public ResponseEntity<?> edit(@PathVariable UUID siteId,@PathVariable UUID id,@RequestBody Edit edit) {
        access.require(siteId);
        Map<String,Object> current=row(siteId,id,true);
        Reply blocked=blocked(current,edit.version(),"version");
        if (blocked!=null) return respond(blocked);
        String name=edit.name()==null?(String)current.get("name"):edit.name().strip();
        String description=edit.description()==null?(String)current.get("description"):edit.description();
        long price=edit.unitPrice()==null?number(current,"unitPrice"):edit.unitPrice();
        int limit=edit.maxPerOrder()==null?(int)number(current,"maxPerOrder"):edit.maxPerOrder();
        String status=edit.status()==null?(String)current.get("status"):edit.status();
        if (!text(name,160) || !validDescription(description) || !validPrice(price,limit)
                || !List.of("ACTIVE","PAUSED").contains(status)
                || !validCapacity((String)current.get("domainKey"),(int)number(current,"totalQty"),limit)) return respond(Reply.invalid());
        sql.update("UPDATE sale_item SET name=?,description=?,unit_price=?,max_per_order=?,status=?,version=version+1 WHERE id=?",
                name,description,price,limit,status,id);
        return changed(siteId,id,"PRODUCT_EDIT",current,"");
    }

    @DeleteMapping("/items/{id}")
    @Transactional
    public ResponseEntity<?> remove(@PathVariable UUID siteId,@PathVariable UUID id,@RequestHeader(value="If-Match",required=false) String match) {
        access.require(siteId);
        Map<String,Object> current=row(siteId,id,true);
        if (match==null || !match.matches("(?:[0-9]{1,18}|\"[0-9]{1,18}\")")) return respond(Reply.invalid());
        Reply blocked=blocked(current,Long.valueOf(match.replace("\"","")),"version");
        if (blocked!=null) return respond(blocked);
        sql.update("UPDATE sale_item SET status='REMOVED',version=version+1 WHERE id=?",id);
        access.audit(siteId,"PRODUCT_REMOVE",id,encode(Map.of("before",current,"after",row(siteId,id,false))));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/items/{id}/inventory")
    @Transactional
    public ResponseEntity<?> stock(@PathVariable UUID siteId,@PathVariable UUID id,@RequestBody Stock input,
                                  @RequestHeader(value="Idempotency-Key",required=false) String key,Principal actor) {
        access.require(siteId);
        return respond(inventory.adjust(siteId, id, actor.getName(), input.version(), input.totalQty(),
            input.reason(), key, id + "/" + encode(input)));
    }

    private ResponseEntity<?> changed(UUID site,UUID item,String action,Map<String,Object> before,String reason) {
        Map<String,Object> updated=row(site,item,false);
        access.audit(site,action,item,encode(Map.of("before",before,"after",updated,"reason",reason)));
        return respond(Reply.of(200,updated));
    }

    private Reply once(Principal actor,UUID site,String operation,UUID target,String key,Object input,Supplier<Reply> command) {
        if (!text(key,128)) return Reply.invalid();
        UUID user=UUID.nameUUIDFromBytes(actor.getName().getBytes(StandardCharsets.UTF_8));
        return store.once(user,"admin/"+site+"/"+operation,key,target+"/"+encode(input),command);
    }

    private Map<String,Object> row(UUID site,UUID id,boolean lock) {
        var product = products.product(site, id, lock);
        if (product == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return product.view();
    }

    private String domain(UUID site,UUID event) {
        return sql.queryForList("SELECT domain_key FROM sales_event WHERE site_id=? AND id=?",String.class,site,event)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new IllegalStateException(failure); }
    }

    private static Reply blocked(Map<String,Object> row,Long version,String column) {
        if (version==null || version<0) return Reply.invalid();
        if ("REMOVED".equals(row.get("status"))) return Reply.error(409,"PRODUCT_REMOVED","제거된 상품입니다.");
        if (number(row,column)!=version) return Reply.error(409,"STALE_VERSION","다른 변경이 저장되었습니다. 최신 값으로 다시 확인하세요.");
        return null;
    }

    private static long number(Map<String,Object> row,String column) { return ((Number)row.get(column)).longValue(); }
    private static boolean text(String value,int maximum) { return value!=null && !value.isBlank() && value.length()<=maximum; }
    private static boolean validDescription(String value) { return value==null || value.length()<=2000; }
    private static boolean validPrice(Long price,Integer limit) {
        return price!=null && limit!=null && limit>0 && price>=0 && price<=Long.MAX_VALUE/limit;
    }
    private static boolean validCapacity(String domain,int total,int limit) {
        return !"cinema".equals(domain) || total<=1 && limit==1;
    }
    private static ResponseEntity<?> respond(Reply result) { return SalesController.response(result); }
}
