package com.ticketing.bootstrap;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SiteInstallationTest {
    @Test void aFreshDatabaseIsBoundOnceAndAnExistingDatabaseIsProtected() {
        String url = System.getenv("JDBC_URL");
        if (url != null) {
            verify(url, System.getenv().getOrDefault("DB_USER", "ticketing"),
                    System.getenv().getOrDefault("DB_PASSWORD", "ticketing"));
            return;
        }
        try (var postgres = new PostgreSQLContainer<>("postgres:17")) {
            postgres.start();
            verify(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        }
    }

    private void verify(String url, String user, String password) {
        JdbcTemplate database = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        String schema = "install_test_" + UUID.randomUUID().toString().replace("-", "");
        database.execute("CREATE SCHEMA " + schema);
        try {
            var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                    user, password);
            JdbcTemplate sql = new JdbcTemplate(source);
            assertThatThrownBy(() -> new InstalledSite("", false)).hasMessageContaining("SITE_SLUG");
            var first = new SiteInstallation(new InstalledSite("hall-a", false), "cinema", "A관", false, "install-key-123", false);
            var other = new SiteInstallation(new InstalledSite("hall-b", false), "cinema", "B관", false, "different-key", false);
            var flyway = Flyway.configure().dataSource(source)
                    .javaMigrations(first.bindSiteDatabase(), first.initializeSiteDatabase()).load();

            sql.execute("CREATE TABLE original_ledger (amount integer)");
            sql.update("INSERT INTO original_ledger VALUES (42)");
            assertThatThrownBy(() -> first.verifyInstallation().migrate(flyway)).hasMessageContaining("empty database");
            assertThat(sql.queryForObject("SELECT amount FROM original_ledger", Integer.class)).isEqualTo(42);
            sql.execute("DROP TABLE original_ledger");

            first.verifyInstallation().migrate(flyway);
            assertThat(sql.queryForList("SELECT slug FROM site", String.class)).containsExactly("hall-a");
            assertThat(sql.queryForObject("SELECT publication_state FROM site", String.class)).isEqualTo("DRAFT");
            assertThat(sql.queryForObject("SELECT count(*) FROM sales_event", Integer.class)).isZero();
            assertThat(sql.queryForList("SELECT username FROM app_account", String.class)).containsExactly("admin");
            String hash = sql.queryForObject("SELECT password_hash FROM app_account", String.class);
            assertThat(new BCryptPasswordEncoder().matches("install-key-123", hash)).isTrue();

            sql.update("UPDATE site SET name='편집한 이름'");
            var reopen = new SiteInstallation(new InstalledSite("hall-a", false), "cinema", "A관", false, "admin", true);
            var nextFlyway = Flyway.configure().dataSource(source)
                    .javaMigrations(reopen.bindSiteDatabase(), reopen.initializeSiteDatabase()).load();
            reopen.verifyInstallation().migrate(nextFlyway);
            assertThatThrownBy(() -> other.verifyInstallation().migrate(flyway)).hasMessageContaining("different site");
            assertThat(sql.queryForObject("SELECT name FROM site", String.class)).isEqualTo("편집한 이름");
            assertThat(sql.queryForObject("SELECT password_hash FROM app_account", String.class)).isEqualTo(hash);
        } finally {
            database.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
