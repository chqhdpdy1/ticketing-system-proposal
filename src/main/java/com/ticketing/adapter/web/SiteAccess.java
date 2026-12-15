package com.ticketing.adapter.web;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class SiteAccess {
    public static final UUID CINEMA = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final JdbcTemplate sql;

    public SiteAccess(JdbcTemplate sql) { this.sql = sql; }

    public String actor() {
        return SecurityContextHolder.getContext().getAuthentication().getName();
    }

    public void require(UUID siteId) {
        String username = actor();
        Integer level = sql.queryForObject("""
            SELECT CASE WHEN count(*) FILTER (WHERE m.site_id=?) > 0 THEN 2
                        WHEN count(*) > 0 THEN 1 ELSE 0 END
            FROM site_membership m JOIN app_account a ON a.id=m.account_id WHERE a.username=?
            """, Integer.class, siteId, username);
        if (level == 0)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "사이트 운영 권한이 필요합니다.");
        if (level == 1) throw missing();
    }

    public boolean operatesSite(String username) {
        return Boolean.TRUE.equals(sql.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM site_membership m JOIN app_account a ON a.id=m.account_id
                          WHERE a.username=?)
            """, Boolean.class, username));
    }

    public boolean managesPlatform(String username) {
        return Boolean.TRUE.equals(sql.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM platform_administrator p JOIN app_account a ON a.id=p.account_id
                          WHERE a.username=?)
            """, Boolean.class, username));
    }

    public void requirePlatform() {
        if (!managesPlatform(actor()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "플랫폼 관리자 권한이 필요합니다.");
    }

    public void audit(UUID siteId, String action, UUID target, String details) {
        sql.update("INSERT INTO admin_audit(site_id,actor,action,target_id,details) VALUES (?,?,?,?,?)",
                siteId, actor(), action, target, details);
    }

    static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "대상을 찾을 수 없습니다.");
    }
}
