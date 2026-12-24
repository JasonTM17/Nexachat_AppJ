package com.nexachat.config;

import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.JwtService;
import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.flyway.autoconfigure.FlywayProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import java.io.IOException;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
public class ProductionConfigurationTest {

    private static final String TEST_JWT_SECRET = "test-only-jwt-secret-with-at-least-32-bytes";

    @Test
    public void productionDatasourceCredentialsRequireEnvironmentValues() throws IOException {
        PropertySource<?> production = new YamlPropertySourceLoader()
                .load("production", new ClassPathResource("application-prod.yml"))
                .get(0);

        assertThat(production.getProperty("spring.datasource.username"))
                .isEqualTo("${DATABASE_USER}");
        assertThat(production.getProperty("spring.datasource.password"))
                .isEqualTo("${DATABASE_PASSWORD}");
        assertThat(production.getProperty("spring.datasource.url")).isEqualTo("${DATABASE_URL}");
        assertThat(production.getProperty("nexachat.jwt.secret")).isEqualTo("${JWT_SECRET}");
        assertThat(production.getProperty("nexachat.storage.root"))
                .isEqualTo("${STORAGE_ROOT:./data/uploads}");
    }

    @Test
    public void productionDatasourceBindsComposeDatabaseEnvironment() throws IOException {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "compose-user",
                "DATABASE_PASSWORD", "compose-password",
                "JWT_SECRET", TEST_JWT_SECRET,
                "STORAGE_ROOT", "/tmp/nexachat-test-uploads")).run(context -> {
            assertThat(context).hasNotFailed();
            DataSourceProperties dataSource = context.getBean(DataSourceProperties.class);
            assertThat(context.getEnvironment().getActiveProfiles()).contains("prod");
            assertThat(dataSource.getUrl()).isEqualTo("jdbc:postgresql://db:5432/nexachat");
            assertThat(dataSource.getUsername()).isEqualTo("compose-user");
            assertThat(dataSource.getPassword()).isEqualTo("compose-password");
            assertThat(context.getEnvironment().getProperty("management.endpoints.web.exposure.include"))
                    .isEqualTo("health");
            assertThat(context.getEnvironment().getProperty("spring.flyway.validate-on-migrate"))
                    .isEqualTo("true");
            assertThat(context.getEnvironment().getProperty("spring.flyway.url"))
                    .isEqualTo("jdbc:postgresql://db:5432/nexachat");
            assertThat(context.getEnvironment().getProperty("spring.flyway.user"))
                    .isEqualTo("compose-user");
            assertThat(context.getEnvironment().getProperty("spring.flyway.password"))
                    .isEqualTo("compose-password");

            HikariConfig hikari = Binder.get(context.getEnvironment())
                    .bind("spring.datasource.hikari", Bindable.ofInstance(new HikariConfig()))
                    .get();
            assertThat(hikari.getConnectionInitSql())
                    .isEqualTo("SET statement_timeout = 10000; SET lock_timeout = 3000");

            FlywayProperties flyway = Binder.get(context.getEnvironment())
                    .bind("spring.flyway", Bindable.ofInstance(new FlywayProperties()))
                    .get();
            assertThat(flyway.getUrl()).isEqualTo("jdbc:postgresql://db:5432/nexachat");
            assertThat(flyway.getUser()).isEqualTo("compose-user");
            assertThat(flyway.getPassword()).isEqualTo("compose-password");
            assertThat(flyway.getInitSqls())
                    .containsExactly("SET statement_timeout = 0; SET lock_timeout = 0");
        });
    }

    @Test
    void productionDatabaseTimeoutsAllowEnvironmentOverrides() {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "compose-user",
                "DATABASE_PASSWORD", "compose-password",
                "JWT_SECRET", TEST_JWT_SECRET,
                "STORAGE_ROOT", "/tmp/nexachat-test-uploads",
                "NEXACHAT_DB_STATEMENT_TIMEOUT_MS", "25000",
                "NEXACHAT_DB_LOCK_TIMEOUT_MS", "4000")).run(context -> {
            assertThat(context).hasNotFailed();
            HikariConfig hikari = Binder.get(context.getEnvironment())
                    .bind("spring.datasource.hikari", Bindable.ofInstance(new HikariConfig()))
                    .get();
            assertThat(hikari.getConnectionInitSql())
                    .isEqualTo("SET statement_timeout = 25000; SET lock_timeout = 4000");
        });
    }

    @Test
    public void productionConfigurationUsesGracefulShutdownBoundedPoolAndUploadLimits() throws IOException {
        PropertySource<?> production = productionProperties();

        assertThat(production.getProperty("server.shutdown")).isEqualTo("graceful");
        assertThat(production.getProperty("server.compression.enabled")).isEqualTo(true);
        assertThat(production.getProperty("spring.lifecycle.timeout-per-shutdown-phase")).isEqualTo("20s");
        assertThat(production.getProperty("spring.jpa.open-in-view")).isEqualTo(false);
        assertThat(production.getProperty("spring.flyway.validate-on-migrate")).isEqualTo(true);
        assertThat(production.getProperty("spring.jackson2.deserialization.fail-on-unknown-properties"))
                .isEqualTo(false);
        assertThat(production.getProperty("spring.datasource.hikari.maximum-pool-size")).isEqualTo(10);
        assertThat(production.getProperty("spring.datasource.hikari.minimum-idle")).isEqualTo(2);
        assertThat(production.getProperty("spring.datasource.hikari.connection-timeout")).isEqualTo(30000);
        assertThat(production.getProperty("spring.datasource.hikari.validation-timeout")).isEqualTo(5000);
        assertThat(production.getProperty("spring.datasource.hikari.max-lifetime")).isEqualTo(1800000);
        assertThat(production.getProperty("spring.datasource.hikari.leak-detection-threshold")).isEqualTo(60000);
        assertThat(production.getProperty("spring.datasource.hikari.connection-init-sql"))
                .isEqualTo("SET statement_timeout = ${NEXACHAT_DB_STATEMENT_TIMEOUT_MS:10000}; "
                        + "SET lock_timeout = ${NEXACHAT_DB_LOCK_TIMEOUT_MS:3000}");
        assertThat(production.getProperty("spring.flyway.url")).isEqualTo("${DATABASE_URL}");
        assertThat(production.getProperty("spring.flyway.user")).isEqualTo("${DATABASE_USER}");
        assertThat(production.getProperty("spring.flyway.password")).isEqualTo("${DATABASE_PASSWORD}");
        assertThat(production.getProperty("spring.servlet.multipart.max-file-size")).isEqualTo("25MB");
        assertThat(production.getProperty("spring.servlet.multipart.max-request-size")).isEqualTo("25MB");
    }

    @Test
    public void productionConfigurationKeepsErrorsRedactedAndLoggingAtInfo() throws IOException {
        PropertySource<?> production = productionProperties();

        assertThat(production.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health");
        assertThat(production.getProperty("spring.web.error.include-exception")).isEqualTo(false);
        assertThat(production.getProperty("spring.web.error.include-message")).isEqualTo("never");
        assertThat(production.getProperty("spring.web.error.include-binding-errors")).isEqualTo("never");
        assertThat(production.getProperty("spring.web.error.include-stacktrace")).isEqualTo("never");
        assertThat(production.getProperty("logging.level.root")).isEqualTo("INFO");
        assertThat(production.getProperty("logging.level.com.nexachat")).isEqualTo("INFO");
    }

    @Test
    public void bootFourPreservesJsonContractsAndSuppressesJdbcDetails() throws IOException {
        PropertySource<?> defaults = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .get(0);

        assertThat(defaults.getProperty("spring.http.converters.preferred-json-mapper")).isEqualTo("jackson2");
        assertThat(defaults.getProperty("spring.websocket.messaging.preferred-json-mapper")).isEqualTo("jackson2");
        assertThat(defaults.getProperty("spring.http.clients.imperative.factory")).isEqualTo("jdk");
        assertThat(defaults.getProperty("logging.level.org.hibernate.orm.jdbc.error")).isEqualTo("OFF");
        assertThat(defaults.getProperty("logging.level.org.hibernate.orm.jdbc.warn")).isEqualTo("OFF");
    }

    @Test
    public void readinessIncludesRefreshReplayConfigurationState() throws IOException {
        PropertySource<?> application = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .get(0);

        assertThat(application.getProperty("management.endpoint.health.group.readiness.include"))
                .asString().contains("refreshReplay");
    }

    @Test
    public void productionDatasourceFailsWhenRequiredCredentialsAreMissing() throws IOException {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "JWT_SECRET", TEST_JWT_SECRET,
                "STORAGE_ROOT", "/tmp/nexachat-test-uploads")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("DATABASE_PASSWORD");
        });
    }

    @Test
    public void productionJwtSecretRejectsTheDevelopmentDefault() {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "DATABASE_PASSWORD", "test-password",
                "JWT_SECRET", "dev-secret-change-me-at-least-64-chars-long-0123456789",
                "STORAGE_ROOT", "/tmp/nexachat-test-uploads")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("known development or low-diversity");
        });
    }

    @Test
    public void productionJwtSecretFailsFastWhenEnvironmentValueIsMissing() {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "DATABASE_PASSWORD", "test-password",
                "STORAGE_ROOT", "/tmp/nexachat-test-uploads")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure().toString())
                    .contains("must be at least 32 bytes (256-bit) for HS256");
        });
    }

    @Test
    public void productionStorageRootFailsFastWhenEnvironmentValueIsMissing() throws IOException {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "DATABASE_PASSWORD", "test-password",
                "JWT_SECRET", TEST_JWT_SECRET)).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("STORAGE_ROOT");
        });
    }

    @Test
    public void productionS3ProviderDoesNotRequireALocalStorageRoot() {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "DATABASE_PASSWORD", "test-password",
                "JWT_SECRET", TEST_JWT_SECRET,
                "NEXACHAT_STORAGE_PROVIDER", "s3",
                "NEXACHAT_STORAGE_S3_ENDPOINT", "https://account.r2.cloudflarestorage.com",
                "NEXACHAT_STORAGE_S3_REGION", "auto",
                "NEXACHAT_STORAGE_S3_BUCKET", "nexachat-test",
                "NEXACHAT_STORAGE_S3_ACCESS_KEY_ID", "test-access-key",
                "NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY", "test-secret-key")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getProperty("nexachat.storage.provider")).isEqualTo("s3");
        });
    }

    @Test
    public void productionAzureProviderDoesNotRequireALocalStorageRoot() {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "DATABASE_PASSWORD", "test-password",
                "JWT_SECRET", TEST_JWT_SECRET,
                "NEXACHAT_STORAGE_PROVIDER", "azure",
                "NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME", "nexachattest",
                "NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY", "dGVzdC1rZXk=",
                "NEXACHAT_STORAGE_AZURE_CONTAINER", "nexachat-uploads")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getProperty("nexachat.storage.provider")).isEqualTo("azure");
        });
    }

    @Test
    public void renderProfileEnforcesProductionJwtSecretAndDataSourceGuards() {
        productionContext(Map.of(
                "DATABASE_URL", "jdbc:postgresql://db:5432/nexachat",
                "DATABASE_USER", "test-user",
                "JWT_SECRET", "short-secret",
                "STORAGE_ROOT", "/var/lib/nexachat"))
                .withPropertyValues("spring.profiles.active=render")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure().toString())
                            .contains("must be at least 32 bytes (256-bit) for HS256");
                });
    }

    private static ApplicationContextRunner productionContext(Map<String, Object> variables) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withInitializer((ConfigurableApplicationContext context) -> {
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    context.getEnvironment().getPropertySources().addFirst(
                            new SystemEnvironmentPropertySource("testEnvironment", variables));
                })
                .withPropertyValues("spring.profiles.active=prod")
                .withUserConfiguration(DataSourceBindingConfiguration.class,
                        ProductionDataSourceConfiguration.class,
                        ProductionJwtConfiguration.class,
                        ProductionJwtSecretGuard.class);
    }

    private static PropertySource<?> productionProperties() throws IOException {
        return new YamlPropertySourceLoader()
                .load("production", new ClassPathResource("application-prod.yml"))
                .get(0);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(DataSourceProperties.class)
    public static class DataSourceBindingConfiguration {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(JwtProperties.class)
    public static class ProductionJwtConfiguration {

        @Bean
        public JwtService jwtService(JwtProperties properties) {
            return new JwtService(properties);
        }
    }
}
