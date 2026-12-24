package com.nexachat.config;

import io.swagger.v3.oas.models.OpenAPI;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import java.io.IOException;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * Verifies Swagger/OpenAPI configuration defaults across profiles and enforces that
 * {@code prod} and {@code render} fail closed whenever any Swagger flag is enabled.
 */
public class SwaggerConfigurationTest {

    @Test
    public void productionAndRenderYamlsHardDisableSwaggerWithoutEnvOverrides() throws IOException {
        for (String resource : List.of("application-prod.yml", "application-render.yml")) {
            PropertySource<?> yaml = new YamlPropertySourceLoader()
                    .load(resource, new ClassPathResource(resource))
                    .get(0);
            assertThat(yaml.getProperty("nexachat.swagger.enabled")).isEqualTo(false);
            assertThat(yaml.getProperty("springdoc.api-docs.enabled")).isEqualTo(false);
            assertThat(yaml.getProperty("springdoc.swagger-ui.enabled")).isEqualTo(false);
        }
    }

    @Test
    public void devYamlEnablesSwaggerByDefault() throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .get(0);
        assertThat(yaml.getProperty("nexachat.swagger.enabled"))
                .isEqualTo("${NEXACHAT_SWAGGER_ENABLED:true}");
        assertThat(yaml.getProperty("springdoc.api-docs.enabled"))
                .isEqualTo("${nexachat.swagger.enabled}");
        assertThat(yaml.getProperty("springdoc.swagger-ui.enabled"))
                .isEqualTo("${nexachat.swagger.enabled}");
        assertThat(yaml.getProperty("springdoc.swagger-ui.path"))
                .isEqualTo("/swagger-ui.html");
    }

    @Test
    public void productionSwaggerGuardRejectsForcedEnableFlagsInProdAndRender() {
        for (String profile : List.of("prod", "render")) {
            for (String flag : List.of(
                    "nexachat.swagger.enabled=true",
                    "springdoc.api-docs.enabled=true",
                    "springdoc.swagger-ui.enabled=true")) {
                new ApplicationContextRunner()
                        .withPropertyValues("spring.profiles.active=" + profile, flag)
                        .withUserConfiguration(ProductionSwaggerGuard.class, OpenApiConfig.class)
                        .run(context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .isInstanceOf(IllegalStateException.class)
                                    .hasMessageContaining("must remain false");
                        });
            }
        }
    }

    @Test
    public void openApiBeanExistsOnlyInNonProdWhenEnabled() {
        new ApplicationContextRunner()
                .withPropertyValues("nexachat.swagger.enabled=true")
                .withUserConfiguration(OpenApiConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenAPI.class);
                    OpenAPI api = context.getBean(OpenAPI.class);
                    assertThat(api.getInfo().getTitle()).isEqualTo("NexaChat API");
                    assertThat(api.getComponents().getSecuritySchemes())
                            .containsKey(OpenApiConfig.BEARER_SCHEME_NAME);
                });

        new ApplicationContextRunner()
                .withPropertyValues("nexachat.swagger.enabled=false")
                .withUserConfiguration(OpenApiConfig.class)
                .run(context -> assertThat(context).doesNotHaveBean(OpenAPI.class));

        for (String profile : List.of("prod", "render")) {
            new ApplicationContextRunner()
                    .withPropertyValues(
                            "spring.profiles.active=" + profile,
                            "nexachat.swagger.enabled=false",
                            "springdoc.api-docs.enabled=false",
                            "springdoc.swagger-ui.enabled=false")
                    .withUserConfiguration(ProductionSwaggerGuard.class, OpenApiConfig.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context).doesNotHaveBean(OpenAPI.class);
                    });
        }
    }
}
