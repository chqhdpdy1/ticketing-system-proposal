package com.ticketing.adapter.web;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/sites/{siteId}")
public class SitePublication {
    private final JdbcTemplate sql;
    private final SiteAccess access;
    private final StorefrontCatalog catalog;

    public SitePublication(JdbcTemplate sql, SiteAccess access, StorefrontCatalog catalog) {
        this.sql = sql;
        this.access = access;
        this.catalog = catalog;
    }

    public record Settings(String name, String description, Long version) {}
    public record Revision(Long version) {}

    @GetMapping("/config")
    public Map<String, Object> config(@PathVariable UUID siteId) {
        access.require(siteId);
        return readConfig(siteId);
    }

    @PatchMapping({"/config", "/settings"})
    @Transactional
    public Map<String, Object> save(@PathVariable UUID siteId, @RequestBody Settings draft) {
        access.require(siteId);
        if (draft.name() == null || draft.name().isBlank() || draft.name().strip().length() > 80
                || draft.description() == null || draft.description().length() > 300)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "사이트 이름과 소개 길이를 확인하세요.");
        checkVersion(draft.version());
        requireUpdate(sql.update("""
            UPDATE site SET name=?,description=?,version=version+1 WHERE id=? AND version=?
            """, draft.name().strip(), draft.description().strip(), siteId, draft.version()));
        access.audit(siteId, "사이트 초안 저장", siteId, draft.name().strip());
        return readConfig(siteId);
    }

    @GetMapping("/preview")
    public ResponseEntity<Map<String, Object>> preview(@PathVariable UUID siteId) {
        access.require(siteId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(catalog.preview(siteId));
    }

    @PostMapping("/publish")
    @Transactional
    public Map<String, Object> publish(@PathVariable UUID siteId, @RequestBody Revision revision) {
        access.require(siteId);
        checkVersion(revision.version());
        requireUpdate(sql.update("""
            UPDATE site SET published_name=name,published_description=description,
                            publication_state='PUBLISHED',version=version+1
            WHERE id=? AND version=?
            """, siteId, revision.version()));
        access.audit(siteId, "사이트 게시", siteId, "초안을 공개했습니다.");
        return readConfig(siteId);
    }

    @PostMapping("/unpublish")
    @Transactional
    public Map<String, Object> unpublish(@PathVariable UUID siteId, @RequestBody Revision revision) {
        access.require(siteId);
        checkVersion(revision.version());
        requireUpdate(sql.update("""
            UPDATE site SET publication_state='UNPUBLISHED',version=version+1
            WHERE id=? AND version=? AND publication_state='PUBLISHED'
            """, siteId, revision.version()));
        access.audit(siteId, "사이트 공개 중지", siteId, "신규 구매 진입을 닫았습니다.");
        return readConfig(siteId);
    }

    private Map<String, Object> readConfig(UUID id) {
        return sql.queryForMap("""
            SELECT id,slug,name,description,version,template_key AS "templateKey",
                   publication_state AS "publicationState",published_name AS "publishedName",
                   published_description AS "publishedDescription"
            FROM site WHERE id=?
            """, id);
    }

    private static void checkVersion(Long version) {
        if (version == null || version < 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "설정 버전을 확인하세요.");
    }

    private static void requireUpdate(int updated) {
        if (updated == 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "공개 상태나 설정이 변경되었습니다. 최신 설정을 불러오세요.");
    }
}
