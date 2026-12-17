package com.cinx.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;
import org.junit.jupiter.api.condition.EnabledIf;

/** Upgrades a database that already holds V1..V12 data to the latest schema, as production does. */
@EnabledIf("dockerAvailable")
class AdminRoleMigrationIT {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Test
    void retiredStaffRolesBecomePlatformAdminWhenTheLatestMigrationsApplyOnTopOfV12() throws Exception {
        try (MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0").withTmpFs(Map.of("/var/lib/mysql", "rw"))) {
            mysql.start();
            flyway(mysql, "12").migrate();
            try (Connection db = DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
                    Statement s = db.createStatement()) {
                account(s, "a-reviewer", "reviewer@example.test", "LEARNER", "CONTENT_REVIEWER");
                account(s, "a-finance", "finance@example.test", "LEARNER", "FINANCE_OPERATOR");
                account(s, "a-admin", "admin@example.test", "LEARNER", "PLATFORM_ADMIN");
                account(s, "a-learner", "learner@example.test", "LEARNER");

                flyway(mysql, null).migrate();

                assertThat(roles(s, "a-reviewer")).containsExactlyInAnyOrder("LEARNER", "PLATFORM_ADMIN");
                assertThat(roles(s, "a-finance")).containsExactlyInAnyOrder("LEARNER", "PLATFORM_ADMIN");
                assertThat(roles(s, "a-admin")).containsExactlyInAnyOrder("LEARNER", "PLATFORM_ADMIN");
                assertThat(roles(s, "a-learner")).containsExactly("LEARNER");
                assertThat(column(s, "SELECT DISTINCT role_code FROM role_permission"))
                        .contains("PLATFORM_ADMIN").doesNotContain("CONTENT_REVIEWER", "FINANCE_OPERATOR", "BREAK_GLASS_ADMIN");
                assertThat(column(s, "SELECT COUNT(*) FROM account_role WHERE role_code NOT IN ('LEARNER', 'INSTRUCTOR', 'PLATFORM_ADMIN')")).containsExactly("0");
                assertThat(column(s, "SELECT COUNT(*) FROM role_composite")).containsExactly("0");
                assertThat(column(s, "SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1"))
                        .containsExactly("13");
            }
        }
    }

    private static Flyway flyway(MySQLContainer<?> mysql, String target) {
        var config = Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
                .locations("classpath:db/migration");
        return (target == null ? config : config.target(target)).load();
    }

    private static void account(Statement s, String id, String email, String... roles) throws Exception {
        s.executeUpdate("INSERT INTO account (id, email, email_normalized, display_name, status, created_at, updated_at) VALUES ('"
                + id + "', '" + email + "', '" + email + "', 'x', 'ACTIVE', NOW(6), NOW(6))");
        for (String role : roles) {
            s.executeUpdate("INSERT INTO account_role (account_id, role_code) VALUES ('" + id + "', '" + role + "')");
        }
    }

    private static List<String> roles(Statement s, String id) throws Exception {
        return column(s, "SELECT role_code FROM account_role WHERE account_id = '" + id + "'");
    }

    private static List<String> column(Statement s, String sql) throws Exception {
        List<String> out = new ArrayList<>();
        try (ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }
}
