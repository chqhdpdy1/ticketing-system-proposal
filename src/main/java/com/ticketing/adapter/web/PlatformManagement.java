package com.ticketing.adapter.web;

import com.ticketing.bootstrap.InstalledSite;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class PlatformManagement {
    private static final List<String> TEMPLATES = List.of("cinema", "goods");
    private static final List<String> RESERVED = List.of("admin", "platform", "api", "assets", "login", "logout");
    private final JdbcTemplate sql;
    private final SiteAccess access;
    private final InstalledSite installed;

    public PlatformManagement(JdbcTemplate sql, SiteAccess access, InstalledSite installed) {
        this.sql = sql;
        this.access = access;
        this.installed = installed;
    }

    public record SiteInput(String slug, String name, String templateKey, UUID initialManagerId) {}

    @GetMapping("/api/platform/sites")
    public List<Map<String, Object>> sites() {
        access.requirePlatform();
        return sql.queryForList("""
            SELECT id,slug,name,template_key AS "templateKey",publication_state AS "publicationState"
            FROM site ORDER BY created_at,id
            """);
    }

    @GetMapping("/api/platform/accounts")
    public Map<String, Object> account(@RequestParam String username) {
        access.requirePlatform();
        return sql.queryForList("SELECT id,username FROM app_account WHERE username=?", username.strip())
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND, "해당 아이디의 계정을 찾을 수 없습니다."));
    }

    @GetMapping("/api/admin/sites/{siteId}/member-accounts")
    public Map<String, Object> siteAccount(@PathVariable UUID siteId, @RequestParam String username) {
        access.require(siteId);
        return account(username);
    }

    @PostMapping("/api/admin/sites")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> create(@RequestBody SiteInput input) {
        access.requirePlatform();
        if (input.slug() == null || !input.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*")
                || input.slug().length() > 63 || RESERVED.contains(input.slug()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "사이트 주소는 영문 소문자·숫자와 중간 하이픈으로 1~63자까지 입력하세요.");
        if (input.name() == null || input.name().isBlank() || input.name().strip().length() > 80
                || input.templateKey() == null || !TEMPLATES.contains(input.templateKey()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "사이트 이름과 템플릿을 확인하세요.");
        String manager = managerName(input.initialManagerId());
        UUID id = UUID.randomUUID();
        int inserted = sql.update("""
            INSERT INTO site(id,slug,name,template_key) VALUES (?,?,?,?) ON CONFLICT (slug) DO NOTHING
            """, id, input.slug(), input.name().strip(), input.templateKey());
        if (inserted == 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 사이트 주소입니다.");
        addMember(id, input.initialManagerId(), manager);
        access.audit(id, "플랫폼 사이트 생성", id, input.slug());
        return Map.of("id", id, "slug", input.slug(), "name", input.name().strip(),
            "templateKey", input.templateKey(), "publicationState", "DRAFT");
    }

    @GetMapping("/api/platform/sites/{siteId}/members")
    public List<Map<String, Object>> members(@PathVariable UUID siteId) {
        access.requirePlatform();
        return sql.queryForList("""
            SELECT a.id,a.username FROM site_membership m JOIN app_account a ON a.id=m.account_id
            WHERE m.site_id=? ORDER BY a.username
            """, siteId);
    }

    @GetMapping("/api/admin/sites/{siteId}/members")
    public List<Map<String, Object>> siteMembers(@PathVariable UUID siteId) {
        access.require(siteId);
        return members(siteId);
    }

    @PutMapping("/api/admin/sites/{siteId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void grant(@PathVariable UUID siteId, @PathVariable UUID userId) {
        access.requirePlatform();
        lockSite(siteId);
        addMember(siteId, userId, managerName(userId));
    }

    @DeleteMapping("/api/admin/sites/{siteId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void revoke(@PathVariable UUID siteId, @PathVariable UUID userId) {
        access.requirePlatform();
        lockSite(siteId);
        if (installed.active() && Boolean.TRUE.equals(sql.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM platform_administrator WHERE account_id=?)", Boolean.class, userId)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "설치 관리자 권한은 유지해야 합니다.");
        int deleted = sql.update("DELETE FROM site_membership WHERE site_id=? AND account_id=?", siteId, userId);
        if (deleted == 0) return;
        if (Boolean.FALSE.equals(sql.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM site_membership WHERE site_id=?)", Boolean.class, siteId)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "마지막 운영자를 회수하려면 다른 운영자를 먼저 배정하세요.");
        access.audit(siteId, "플랫폼 운영자 회수", userId, managerName(userId));
    }

    private void lockSite(UUID siteId) {
        if (sql.queryForList("SELECT id FROM site WHERE id=? FOR UPDATE", UUID.class, siteId).isEmpty())
            throw SiteAccess.missing();
    }

    private String managerName(UUID userId) {
        return sql.queryForList("SELECT username FROM app_account WHERE id=?", String.class, userId)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "운영자로 지정할 계정을 확인하세요."));
    }

    private void addMember(UUID siteId, UUID userId, String username) {
        int inserted = sql.update("""
            INSERT INTO site_membership(site_id,account_id) VALUES (?,?) ON CONFLICT DO NOTHING
            """, siteId, userId);
        if (inserted == 1) access.audit(siteId, "플랫폼 운영자 배정", userId, username);
    }
}
