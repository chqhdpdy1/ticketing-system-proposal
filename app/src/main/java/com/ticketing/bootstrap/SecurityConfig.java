package com.ticketing.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;

@Configuration
public class SecurityConfig {
    @Bean BCryptPasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean UserDetailsService users(JdbcTemplate sql) {
        return username -> sql.query("SELECT username,password_hash,role FROM app_account WHERE username=?",
            (row,n) -> User.withUsername(row.getString("username")).password(row.getString("password_hash"))
                .roles("ADMIN".equals(row.getString("role")) ? new String[]{"ADMIN","BUYER"} : new String[]{"BUYER"})
                .build(), username).stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    @Bean SecurityFilterChain security(HttpSecurity http, ObjectMapper json, InstalledSite installed) throws Exception {
        return http.authorizeHttpRequests(auth -> {
            if (installed.active()) {
                auth.requestMatchers("/api/platform/**", "/api/events", "/api/events/**",
                        "/api/accounts", "/api/holds/**", "/api/orders", "/api/orders/**",
                        "/api/storefront/**", "/api/admin/events", "/api/admin/events/**",
                        "/api/admin/outbox/**").denyAll();
                auth.requestMatchers(HttpMethod.POST, "/api/admin/sites").denyAll();
            }
            auth
                .requestMatchers("/", "/index.html", "/assets/**", "/api/me", "/error").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/accounts", "/api/sites/*/accounts").permitAll()
                .requestMatchers(HttpMethod.GET, "/cinema", "/cinema/*", "/admin", "/platform", "/goods", "/goods/*",
                                 "/s/*", "/s/*/*", "/admin/preview/*", "/api/ready",
                                 "/api/sites/*/catalog", "/api/sites/*/events/*/items",
                                 "/api/product-images/*/*", "/api/movie-posters/*/*",
                                 "/api/storefront/**", "/api/events/*/items").permitAll()
                .requestMatchers("/api/admin/sites", "/api/admin/sites/**", "/api/platform/**").authenticated()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/events").hasRole("ADMIN")
                .anyRequest().authenticated();
            })
            .formLogin(login -> login
                .loginPage("/").loginProcessingUrl("/login")
                .successHandler((req,res,a) -> res.setStatus(204))
                .failureHandler((req,res,e) -> error(json,res,401,"LOGIN_FAILED","계정을 확인하세요.")).permitAll())
            .logout(logout -> logout.logoutSuccessHandler((req,res,a) -> res.setStatus(204)))
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((req,res,e) -> error(json,res,401,"UNAUTHENTICATED","로그인이 필요합니다."))
                .accessDeniedHandler((req,res,e) -> {
                    var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                    boolean anonymous = auth == null || auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken;
                    error(json,res,anonymous ? 401 : 403,anonymous ? "UNAUTHENTICATED" : "FORBIDDEN","인증 또는 요청 권한을 확인하세요.");
                }))
            .build();
    }

    private void error(ObjectMapper json, HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        json.writeValue(response.getOutputStream(), Map.of("code", code, "message", message,
            "requestId", UUID.randomUUID().toString()));
    }
}
