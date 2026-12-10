package com.nexachat.social;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@link AppUpdateProperties} for Spring Boot binding. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AppUpdateProperties.class)
public class SocialAppUpdateConfiguration {
}
