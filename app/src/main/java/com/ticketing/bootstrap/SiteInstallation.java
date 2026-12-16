package com.ticketing.bootstrap;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@Configuration(proxyBeanMethods = false)
class SiteMigrationConfiguration {
    @Bean FlywayMigrationStrategy migrationMode(InstalledSite site, Optional<SiteInstallation> installation) {
        if (site.active()) return installation.orElseThrow().verifyInstallation();
        return Flyway::migrate;
    }
}

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "site.slug")
class SiteInstallation {
    private final String slug;
    private final String template;
    private final String name;
    private final boolean demo;
    private final String password;
    private final boolean localAdmin;

    SiteInstallation(InstalledSite site, @Value("${site.template}") String template,
            @Value("${site.name}") String name, @Value("${site.demo:false}") boolean demo,
            @Value("${site.admin.password:}") String password,
            @Value("${site.local.admin:false}") boolean localAdmin) {
        this.slug = site.slug();
        if (!slug.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || slug.length() > 63
                || !List.of("cinema", "goods").contains(template) || name.isBlank() || name.strip().length() > 80
                || demo && (!"cinema".equals(slug) || !"cinema".equals(template)))
            throw new IllegalArgumentException("Invalid installation slug, template, demo flag or name");
        this.template = template;
        this.name = name.strip();
        this.demo = demo;
        this.password = password;
        this.localAdmin = localAdmin;
    }

    FlywayMigrationStrategy verifyInstallation() {
        return flyway -> {
            JdbcTemplate sql = new JdbcTemplate(flyway.getConfiguration().getDataSource());
            if (Boolean.TRUE.equals(sql.queryForObject("SELECT to_regclass('site_installation') IS NOT NULL", Boolean.class))) {
                boolean matches = Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM site_installation WHERE slug=? AND template_key=? AND demo=?)
                    """, Boolean.class, slug, template, demo));
                if (!matches) throw new IllegalStateException("This database belongs to a different site installation.");
            } else if (Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=current_schema()
                        AND table_type='BASE TABLE' AND table_name <> 'flyway_schema_history')
                    """, Boolean.class))) {
                throw new IllegalStateException("A new site requires an empty database. The existing database was left untouched.");
            }
            flyway.migrate();
            // Another installer may have won the first-start race between inspection and Flyway's lock.
            if (!Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM site_installation b JOIN site s
                        ON s.slug=b.slug AND s.template_key=b.template_key
                        WHERE b.slug=? AND b.template_key=? AND b.demo=?)
                    """, Boolean.class, slug, template, demo)))
                throw new IllegalStateException("This database belongs to a different site installation.");
        };
    }

    @Bean JavaMigration bindSiteDatabase() { return new V0_1__Bind_site_database(); }
    @Bean JavaMigration initializeSiteDatabase() { return new V10_1__Initialize_site_database(); }

    private static JdbcTemplate jdbc(Context context) {
        return new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
    }

    class V0_1__Bind_site_database extends BaseJavaMigration {
        @Override public void migrate(Context context) {
            JdbcTemplate sql = jdbc(context);
            sql.execute("""
                CREATE TABLE site_installation (
                    singleton boolean PRIMARY KEY CHECK (singleton),
                    slug text NOT NULL, template_key text NOT NULL, demo boolean NOT NULL
                )
                """);
            sql.update("INSERT INTO site_installation VALUES (true,?,?,?)", slug, template, demo);
        }
    }

    class V10_1__Initialize_site_database extends BaseJavaMigration {
        @Override public void migrate(Context context) {
            JdbcTemplate sql = jdbc(context);
            // Only a fresh install claimed by V0.1 may replace historical migration fixtures.
            boolean claimed = Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM site_installation WHERE slug=? AND template_key=? AND demo=?)
                """, Boolean.class, slug, template, demo));
            if (!claimed || Boolean.TRUE.equals(sql.queryForObject("SELECT EXISTS(SELECT 1 FROM hold)", Boolean.class)))
                throw new IllegalStateException("Refusing to initialize an existing sales ledger.");
            // A blank custom site must not inherit the cinema demo catalog.
            boolean localDefault = (localAdmin || demo) && password.equals("admin");
            if (password.isBlank() || password.getBytes(StandardCharsets.UTF_8).length > 72
                    || !localDefault && password.length() < 8)
                throw new IllegalArgumentException("Supply SITE_ADMIN_PASSWORD for first installation (8+ characters for new sites).");

            sql.update("DELETE FROM goods_variant");
            if (!demo) {
                sql.update("DELETE FROM screening_seat");
                sql.update("DELETE FROM screening");
                sql.update("DELETE FROM movie");
            }
            sql.update("""
                DELETE FROM inventory i USING sale_item s, sales_event e
                WHERE i.sale_item_id=s.id AND s.event_id=e.id AND (NOT ? OR e.domain_key='goods')
                """, demo);
            sql.update("""
                DELETE FROM sale_item s USING sales_event e WHERE s.event_id=e.id AND (NOT ? OR e.domain_key='goods')
                """, demo);
            sql.update("DELETE FROM sales_event WHERE NOT ? OR domain_key='goods'", demo);
            if (demo) {
                sql.update("DELETE FROM site WHERE slug='goods'");
                sql.update("UPDATE site SET name=?, published_name=? WHERE slug='cinema'", name, name);
            } else {
                sql.update("DELETE FROM site_customer");
                sql.update("DELETE FROM site_membership");
                sql.update("DELETE FROM site");
                sql.update("DELETE FROM app_account WHERE role='BUYER'");
                UUID siteId = UUID.randomUUID();
                sql.update("INSERT INTO site(id,slug,name,template_key) VALUES (?,?,?,?)", siteId, slug, name, template);
                sql.update("""
                    INSERT INTO site_membership(site_id,account_id) SELECT ?,id FROM app_account WHERE username='admin'
                    """, siteId);
            }
            sql.update("UPDATE app_account SET password_hash=? WHERE username='admin'", new BCryptPasswordEncoder().encode(password));
            sql.execute("CREATE UNIQUE INDEX one_site_per_installation ON site ((true))");
        }
    }
}
