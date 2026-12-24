package com.nexachat.attachment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
/**
 * Azure Blob Storage coordinates and credentials; {@link #toString()} redacts the key.
 */
@ConfigurationProperties(prefix = "nexachat.storage.azure")
public record AzureBlobStorageProperties(
        String endpoint,
        String accountName,
        String accountKey,
        String container) {

    public AzureBlobStorageProperties {
        endpoint = normalized(endpoint);
        accountName = normalized(accountName);
        accountKey = normalized(accountKey);
        container = normalized(container);

        List<String> missing = new ArrayList<>();
        if (accountName.isEmpty()) {
            missing.add("NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME");
        }
        if (accountKey.isEmpty()) {
            missing.add("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY");
        }
        if (container.isEmpty()) {
            missing.add("NEXACHAT_STORAGE_AZURE_CONTAINER");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Azure storage selected but required settings are missing: "
                    + String.join(", ", missing));
        }

        if (!endpoint.isEmpty()) {
            endpoint = stripTrailingSlashes(endpoint);
            validateEndpointUrl(endpoint);
        }
    }

    /** Returns the explicit endpoint (stripped of trailing slashes) or the standard Azure Blob HTTPS URL. */
    public String resolvedEndpoint() {
        return endpoint.isEmpty()
                ? "https://" + accountName + ".blob.core.windows.net"
                : endpoint;
    }

    @Override
    public String toString() {
        return "AzureBlobStorageProperties[endpoint=" + resolvedEndpoint()
                + ", accountName=" + accountName
                + ", accountKey=[REDACTED]"
                + ", container=" + container + "]";
    }

    private static String normalized(String value) {
        return value == null ? "" : value.strip();
    }

    private static String stripTrailingSlashes(String value) {
        String out = value;
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static void validateEndpointUrl(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("NEXACHAT_STORAGE_AZURE_ENDPOINT must be an absolute HTTP(S) URL");
        }
        String scheme = uri.getScheme();
        if (uri.getHost() == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getUserInfo() != null
                || uri.getQuery() != null
                || uri.getFragment() != null) {
            throw new IllegalStateException("NEXACHAT_STORAGE_AZURE_ENDPOINT must be an absolute HTTP(S) URL");
        }
    }
}
