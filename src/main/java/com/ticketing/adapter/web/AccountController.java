package com.ticketing.adapter.web;

import com.ticketing.core.domain.Reply;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@RestController
public class AccountController {
    public record Registration(String username, String password) {}
    private final JdbcTemplate sql;
    private final PasswordEncoder passwords;
    private final PurchaseScope scope;

    public AccountController(JdbcTemplate sql, PasswordEncoder passwords, PurchaseScope scope) {
        this.sql = sql;
        this.passwords = passwords;
        this.scope = scope;
    }

    @Transactional
    @PostMapping({"/api/accounts", "/api/sites/{slug}/accounts"})
    public ResponseEntity<?> register(@PathVariable(required=false) String slug, @RequestBody Registration input) {
        UUID site = scope.publishedSite(slug == null ? "cinema" : slug);
        if (input.username() == null || !input.username().matches("[a-z][a-z0-9_]{2,31}") ||
            input.password() == null || input.password().isBlank() || input.password().length() < 8 ||
            input.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            return SalesController.response(Reply.error(400, "INVALID_ACCOUNT",
                "아이디는 소문자로 시작하는 영문 소문자·숫자·밑줄 3~32자, 비밀번호는 8자 이상 72바이트 이하로 입력하세요."));
        }
        UUID id = UUID.nameUUIDFromBytes(input.username().getBytes(StandardCharsets.UTF_8));
        int inserted = sql.update("""
            INSERT INTO app_account(id,username,password_hash,role) VALUES (?,?,?,'BUYER')
            ON CONFLICT DO NOTHING
            """, id, input.username(), passwords.encode(input.password()));
        if (inserted == 0) return SalesController.response(Reply.error(409, "USERNAME_TAKEN", "이미 사용 중인 아이디입니다."));
        scope.addCustomer(site, id);
        return ResponseEntity.status(201).body(java.util.Map.of("username", input.username()));
    }
}
