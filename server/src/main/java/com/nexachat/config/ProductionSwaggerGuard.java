package com.nexachat.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import java.util.List;
/**
 * Fail-closed startup guard preventing OpenAPI/Swagger exposure under {@code prod} or
 * {@code render} profiles even if overridden via CLI arguments or environment variables.
 */
@Configuration(proxyBeanMethods = false)
@Profile({"prod", "render"})
public class ProductionSwaggerGuard {

    private static final List<String> GUARDED_FLAGS = List.of(
            "nexachat.swagger.enabled",
            "springdoc.api-docs.enabled",
            "springdoc.swagger-ui.enabled"
    );

    @Bean
    public static BeanFactoryPostProcessor rejectSwaggerInProduction(Environment environment) {
        return beanFactory -> {
            for (String property : GUARDED_FLAGS) {
                String value;
                try {
                    value = environment.getProperty(property);
                } catch (IllegalArgumentException unresolved) {
                    continue;
                }
                if (value != null && Boolean.parseBoolean(value.trim())) {
                    throw new IllegalStateException(
                            property + " must remain false when prod or render profile is active");
                }
            }
        };
    }
}
