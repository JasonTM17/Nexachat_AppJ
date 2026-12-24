package com.nexachat.migration;

import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Flyway migrates an empty database through the shipped chain and validates. */
class FlywayFreshSchemaIT {

    @Test
    void migrateEmptyDatabaseThenValidate() {
        try (PostgresTestDatabase database = PostgresTestDatabase.create("flyway-fresh")) {
            Flyway flyway = Flyway.configure()
                    .dataSource(database.jdbcUrl(), database.username(), database.password())
                    .load();
            flyway.migrate();
            flyway.validate();

            JdbcTemplate jdbc = new JdbcTemplate(database.dataSource());
            List<String> versions = jdbc.queryForList(
                    "SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class);
            assertThat(versions).isNotEmpty();
            assertThat(versions.getFirst()).matches("1|V1.*");
            int tableCount = jdbc.queryForObject(
                    """
                    SELECT count(*) FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                    """,
                    Integer.class);
            assertThat(tableCount).isGreaterThan(10);

            // V102 ships the full E2EE runtime policy enabled by default:
            // activation forced ON, signed v2 required, Android settings UI
            // visible, and the maximum 20 active devices per user.
            var policy = jdbc.queryForMap("""
                    SELECT activation_enabled, require_v2, settings_ui_enabled, max_active_devices, revision
                    FROM e2ee_settings WHERE id = 1
                    """);
            assertThat(policy.get("activation_enabled")).isEqualTo(true);
            assertThat(policy.get("require_v2")).isEqualTo(true);
            assertThat(policy.get("settings_ui_enabled")).isEqualTo(true);
            assertThat(((Number) policy.get("max_active_devices")).intValue()).isEqualTo(20);
            assertThat(((Number) policy.get("revision")).longValue()).isEqualTo(2L);
        }
    }
}
