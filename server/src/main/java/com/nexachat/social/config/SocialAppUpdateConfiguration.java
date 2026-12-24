package com.nexachat.social.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
/** Registers {@link AppUpdateProperties} and {@link AppUpdateWebhookProperties} for Spring Boot binding. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AppUpdateProperties.class, AppUpdateWebhookProperties.class})
public class SocialAppUpdateConfiguration {
}
