package com.nexachat.admin.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
/** Registers {@link AdminOpsProperties} for the Admin Ops/Release dashboard. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AdminOpsProperties.class)
public class AdminOpsConfiguration {
}
