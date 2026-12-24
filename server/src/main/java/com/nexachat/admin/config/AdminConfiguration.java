package com.nexachat.admin.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
/** Wires admin configuration properties for the {@code com.nexachat.admin} feature set. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AdminProperties.class, AdminAuditProperties.class})
public class AdminConfiguration {
}
