package com.nexachat.maps.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
/**
 * Registers the maps proxy property record and fails startup fast when the
 * feature is enabled without an identifying User-Agent, so the process never
 * silently violates the OSM/Nominatim usage policy.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MapProxyProperties.class)
public class MapsConfiguration {

    private final MapProxyProperties properties;

    public MapsConfiguration(MapProxyProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void validate() {
        if (properties.enabled() && properties.userAgent().isBlank()) {
            throw new IllegalStateException("nexachat.maps.user-agent is required when nexachat.maps.enabled is true");
        }
    }
}
