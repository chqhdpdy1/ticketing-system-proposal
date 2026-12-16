package com.ticketing.adapter.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.core.application.InventoryService;
import com.ticketing.core.domain.Reply;
import com.ticketing.core.port.ManagedInventoryPort;
import com.ticketing.core.port.SalesStorePort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class ProductManagementService {
    public record Create(String externalRef,String name,String description,Long unitPrice,Integer maxPerOrder,Integer totalQty,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String imageDataUrl) {}
    public record Edit(Long version,String name,String description,Long unitPrice,Integer maxPerOrder,String status,
                       String imageDataUrl) {}
    public record Stock(Long version,Integer totalQty,String reason) {}

    private final JdbcTemplate sql;
    private final SiteAccess access;
    private final SalesStorePort store;
    private final ObjectMapper json;
    private final ManagedInventoryPort products;
    private final InventoryService inventory;

    public ProductManagementService(JdbcTemplate sql, SiteAccess access, SalesStorePort store, ObjectMapper json,
                                       ManagedInventoryPort products, InventoryService inventory) {
        this.sql=sql;
        this.access=access;
        this.store=store;
        this.json=json;
        this.products=products;
        this.inventory=inventory;
    }

    public Map<String,Object> items(UUID siteId,UUID eventId,String status) {
        access.require(siteId);
        domain(siteId,eventId);
        if (status != null && !List.of("ACTIVE","PAUSED","REMOVED").contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return Map.of("items", CatalogImages.links(siteId, products.products(siteId, eventId, status)));
    }

    public Map<String,Object> item(UUID siteId,UUID id) {
        access.require(siteId);
        return row(siteId,id,false);
    }

    @Transactional
    public Reply create(UUID siteId,UUID eventId,Create input, String key, String actor) {
        access.require(siteId);
        String domain=domain(siteId,eventId);
        if (!text(input.externalRef(),160) || !text(input.name(),160) || !validPrice(input.unitPrice(),input.maxPerOrder())
                || input.totalQty()==null || input.totalQty()<0 || !validDescription(input.description())
                || !validCapacity(domain,input.totalQty(),input.maxPerOrder())) return Reply.invalid();
        CatalogImage photo=CatalogImage.parse(input.imageDataUrl());
        if (photo!=null && !"goods".equals(domain)) return Reply.invalid();
        return once(actor,siteId,"create-product",eventId,key,input,() -> {
            UUID id=UUID.randomUUID();
            int inserted=sql.update("""
                INSERT INTO sale_item(id,event_id,external_ref,name,description,unit_price,max_per_order,status)
                VALUES(?,?,?,?,?,?,?,'PAUSED') ON CONFLICT(event_id,external_ref) DO NOTHING
                """,id,eventId,input.externalRef().strip(),input.name().strip(),input.description()==null?"":input.description(),
                    input.unitPrice(),input.maxPerOrder());
            if (inserted==0) return Reply.error(409,"DUPLICATE_REF","이 이벤트에서 이미 사용 중인 상품 코드입니다.");
            sql.update("INSERT INTO inventory(sale_item_id,total_qty) VALUES(?,?)",id,input.totalQty());
            if (photo!=null) savePhoto(id,photo);
            if ("cinema".equals(domain)) {
                sql.update("INSERT INTO screening_seat(screening_id,seat_code,sale_item_id) SELECT id,?,? FROM screening WHERE event_id=?",
                        input.externalRef().strip(),id,eventId);
            }
            Map<String,Object> result=row(siteId,id,false);
            access.audit(siteId,"PRODUCT_CREATE",id,encode(result));
            return Reply.of(201,result);
        });
    }

    @Transactional
    public Reply edit(UUID siteId,UUID id,Edit edit) {
        access.require(siteId);
        // Finish decoding before taking the inventory lock used by concurrent purchases.
        CatalogImage photo=CatalogImage.parse(edit.imageDataUrl());
        Map<String,Object> current=row(siteId,id,true);
        Reply blocked=blocked(current,edit.version(),"version");
        if (blocked!=null) return blocked;
        String name=edit.name()==null?(String)current.get("name"):edit.name().strip();
        String description=edit.description()==null?(String)current.get("description"):edit.description();
        long price=edit.unitPrice()==null?number(current,"unitPrice"):edit.unitPrice();
        int limit=edit.maxPerOrder()==null?(int)number(current,"maxPerOrder"):edit.maxPerOrder();
        String status=edit.status()==null?(String)current.get("status"):edit.status();
        if (!text(name,160) || !validDescription(description) || !validPrice(price,limit)
                || !List.of("ACTIVE","PAUSED").contains(status)
                || !validCapacity((String)current.get("domainKey"),(int)number(current,"totalQty"),limit)) return Reply.invalid();
        if (edit.imageDataUrl()!=null) {
            if (!"goods".equals(current.get("domainKey"))) return Reply.invalid();
            savePhoto(id,photo);
        }
        sql.update("UPDATE sale_item SET name=?,description=?,unit_price=?,max_per_order=?,status=?,version=version+1 WHERE id=?",
                name,description,price,limit,status,id);
        return changed(siteId,id,"PRODUCT_EDIT",current,"");
    }

    @Transactional
    public Reply remove(UUID siteId,UUID id,Long version) {
        access.require(siteId);
        Map<String,Object> current=row(siteId,id,true);
        Reply blocked=blocked(current,version,"version");
        if (blocked!=null) return blocked;
        sql.update("UPDATE sale_item SET status='REMOVED',version=version+1 WHERE id=?",id);
        savePhoto(id,null);
        access.audit(siteId,"PRODUCT_REMOVE",id,encode(Map.of("before",current,"after",row(siteId,id,false))));
        return Reply.of(204,Map.of());
    }

    @Transactional
    public Reply stock(UUID siteId,UUID id,Stock input, String key, String actor) {
        access.require(siteId);
        Reply result=inventory.adjust(siteId, id, actor, input.version(), input.totalQty(),
            input.reason(), key, id + "/" + encode(input));
        return result.status()==200 ? Reply.of(200,CatalogImages.link(siteId,result.body())) : result;
    }

    private void savePhoto(UUID item,CatalogImage photo) {
        if (photo==null) {
            sql.update("DELETE FROM product_photo WHERE item_id=?",item);
            return;
        }
        sql.update("""
            INSERT INTO product_photo(item_id,photo_id,content_type,image_bytes) VALUES (?,?,?,?)
            ON CONFLICT(item_id) DO UPDATE SET photo_id=excluded.photo_id,
                content_type=excluded.content_type,image_bytes=excluded.image_bytes
            """,item,UUID.randomUUID(),photo.type(),photo.bytes());
    }

    private Reply changed(UUID site,UUID item,String action,Map<String,Object> before,String reason) {
        Map<String,Object> updated=row(site,item,false);
        access.audit(site,action,item,encode(Map.of("before",before,"after",updated,"reason",reason)));
        return Reply.of(200,updated);
    }

    private Reply once(String actor,UUID site,String operation,UUID target,String key,Create input,Supplier<Reply> command) {
        if (!text(key,128)) return Reply.invalid();
        UUID user=UUID.nameUUIDFromBytes(actor.getBytes(StandardCharsets.UTF_8));
        // Keep pre-photo keys replayable, but never store uploaded data in the request ledger.
        String fingerprint=encode(input);
        if (input.imageDataUrl()!=null) {
            try {
                byte[] bytes=MessageDigest.getInstance("SHA-256").digest(fingerprint.getBytes(StandardCharsets.UTF_8));
                fingerprint="sha256:"+HexFormat.of().formatHex(bytes);
            } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        }
        return store.once(user,"admin/"+site+"/"+operation,key,target+"/"+fingerprint,command);
    }

    private Map<String,Object> row(UUID site,UUID id,boolean lock) {
        var product = products.product(site, id, lock);
        if (product == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return CatalogImages.link(site, product.view());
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
}
