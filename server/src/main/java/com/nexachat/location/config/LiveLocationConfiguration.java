package com.nexachat.location.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
/** Registers live-location properties. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LiveLocationProperties.class)
public class LiveLocationConfiguration {
}
