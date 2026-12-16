package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class V6__Customer_accounts extends BaseJavaMigration {
    @Override public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        try (var sql = connection.createStatement()) {
            sql.execute("""
                CREATE TABLE app_account (
                    id uuid PRIMARY KEY, username varchar(32) NOT NULL UNIQUE,
                    password_hash text NOT NULL, role text NOT NULL CHECK (role IN ('ADMIN','BUYER')),
                    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
                );
                CREATE TABLE site_customer (
                    site_id uuid NOT NULL REFERENCES site(id), account_id uuid NOT NULL REFERENCES app_account(id),
                    suspended boolean NOT NULL DEFAULT false, joined_at timestamptz NOT NULL DEFAULT clock_timestamp(),
                    PRIMARY KEY(site_id,account_id)
                );
                """);
        }
        // Preserve the name-derived identities already stored on holds and orders.
        String hash = new BCryptPasswordEncoder().encode("ticketing-demo");
        try (var add = connection.prepareStatement(
                "INSERT INTO app_account(id,username,password_hash,role) VALUES (?,?,?,?)")) {
            for (int i = 0; i <= 50; i++) {
                String name = i == 0 ? "admin" : "buyer" + i;
                add.setObject(1, UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
                add.setString(2, name);
                add.setString(3, hash);
                add.setString(4, i == 0 ? "ADMIN" : "BUYER");
                add.addBatch();
            }
            add.executeBatch();
        }
        try (var sql = connection.createStatement()) {
            sql.execute("""
                INSERT INTO site_customer(site_id,account_id)
                SELECT s.id,a.id FROM site s CROSS JOIN app_account a WHERE s.slug='cinema' AND a.role='BUYER'
                UNION
                SELECT e.site_id,a.id FROM hold h JOIN app_account a ON a.id=h.user_id
                JOIN sale_item i ON i.id=h.sale_item_id JOIN sales_event e ON e.id=i.event_id;
                """);
        }
    }
}
