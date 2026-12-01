package com.nexachat.config;

import com.nexachat.common.dto.JwtPrincipal;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Configures interactive OpenAPI / Swagger documentation exclusively outside production
 * profiles ({@code prod} and {@code render}). Authenticated controllers inject
 * {@link JwtPrincipal}, so it is hidden from generated operation parameters.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!prod & !render")
@ConditionalOnProperty(prefix = "nexachat.swagger", name = "enabled", havingValue = "true")
public class OpenApiConfig {

    public static final String BEARER_SCHEME_NAME = "bearerAuth";

    static {
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(JwtPrincipal.class);
    }

    @Bean
    public OpenAPI nexachatOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("NexaChat API")
                        .version("v1")
                        .description("Non-production interactive REST API documentation for local and staging verification."))
                .components(new Components()
                        .addSecuritySchemes(BEARER_SCHEME_NAME, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Paste a valid access JWT issued by /api/v1/auth/login.")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME_NAME));
    }
}
