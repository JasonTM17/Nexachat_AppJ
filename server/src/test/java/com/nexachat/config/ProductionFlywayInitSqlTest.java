package com.nexachat.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots Spring Boot's real prod-profile Flyway auto-configuration against a
 * scratch PostgreSQL database so init-sql syntax regressions fail in CI instead
 * of crashing production startup.
 */
class ProductionFlywayInitSqlTest {

    private static final String JDBC_URL =
            env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test");
    private static final String DB_USER = env("IT_DB_USER", "nexachat");
    private static final String DB_PASSWORD = env("IT_DB_PASSWORD", "nexachat");

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Test
    void prodProfileFlywayAutoConfigurationMigratesAndDisablesSessionTimeouts() throws Exception {
        String database = "nexachat_flyway_init_" + System.nanoTime();
        createDatabase(database);
        try {
            String scratchUrl = serverBaseUrl() + database;
            Map<String, Object> env = Map.of(
                    "DATABASE_URL", scratchUrl,
                    "DATABASE_USER", DB_USER,
                    "DATABASE_PASSWORD", DB_PASSWORD,
                    "JWT_SECRET", "test-only-jwt-secret-with-at-least-32-bytes",
                    "STORAGE_ROOT", System.getProperty("java.io.tmpdir") + "/nexachat-flyway-init-test");

            new ApplicationContextRunner()
                    .withInitializer(new ConfigDataApplicationContextInitializer())
                    .withInitializer(context -> {
                        context.getEnvironment().getPropertySources()
                                .remove("systemProperties");
                        context.getEnvironment().getPropertySources()
                                .remove("systemEnvironment");
                        context.getEnvironment().getPropertySources().addFirst(
                                new SystemEnvironmentPropertySource("testEnvironment", env));
                    })
                    .withPropertyValues("spring.profiles.active=prod")
                    .withConfiguration(AutoConfigurations.of(
                            DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
                    .run(context -> {
                        assertThat(context).as("prod Flyway context startup on PostgreSQL").hasNotFailed();
                        Flyway flyway = context.getBean(Flyway.class);
                        assertThat(flyway.getConfiguration().getInitSql())
                                .isEqualTo("SET statement_timeout = 0; SET lock_timeout = 0");
                        assertThat(flyway.info().current()).isNotNull();
                        assertThat(Integer.parseInt(flyway.info().current().getVersion().getVersion()))
                                .isGreaterThanOrEqualTo(87);

                        try (Connection connection = flyway.getConfiguration().getDataSource().getConnection();
                             Statement statement = connection.createStatement()) {
                            assertThat(querySingleValue(statement, "SHOW statement_timeout"))
                                    .isIn("0", "0ms");
                            assertThat(querySingleValue(statement, "SHOW lock_timeout"))
                                    .isIn("0", "0ms");
                        } catch (Exception e) {
                            throw new AssertionError("Flyway connection init-sql verification failed", e);
                        }
                    });
        } finally {
            dropDatabase(database);
        }
    }

    private static String querySingleValue(Statement statement, String sql) throws Exception {
        try (ResultSet rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1);
        }
    }

    private static String serverBaseUrl() {
        return JDBC_URL.substring(0, JDBC_URL.lastIndexOf('/') + 1);
    }

    private static void createDatabase(String database) throws Exception {
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE DATABASE " + database);
        }
    }

    private static void dropDatabase(String database) throws Exception {
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static Connection adminConnection() throws Exception {
        return DriverManager.getConnection(serverBaseUrl() + "postgres", DB_USER, DB_PASSWORD);
    }
}
