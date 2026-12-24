package com.nexachat.admin.model;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.Locale;
import java.util.regex.Pattern;
/**
 * Read-only release identity for this server instance.
 *
 * <p>Values come from build/runtime configuration and common deployment
 * environment variables. Missing or unsafe values collapse to
 * {@code "unknown"}; the result is safe to publish on the anonymous runtime
 * metadata endpoint (no hostnames, paths, secrets or arbitrary env content).
 */
@Component
public class OpsReleaseMetadata {

    public record ReleaseMetadata(String releaseSha, String version, String builtAt) {
        public static ReleaseMetadata unknown() {
            return new ReleaseMetadata("unknown", "unknown", "unknown");
        }

        public boolean hasReleaseSha() {
            return releaseSha != null && !"unknown".equalsIgnoreCase(releaseSha);
        }

        public boolean hasVersion() {
            return version != null && !"unknown".equalsIgnoreCase(version);
        }
    }

    private static final String UNKNOWN = "unknown";
    private static final Pattern SAFE_TOKEN = Pattern.compile("[A-Za-z0-9._+-]{1,128}");
    private static final Pattern SAFE_TIMESTAMP = Pattern.compile("[A-Za-z0-9._:+-]{1,64}");

    private final ReleaseMetadata metadata;
    private final Environment environment;

    public OpsReleaseMetadata(Environment environment) {
        this.environment = environment;
        this.metadata = resolve(environment);
    }

    public ReleaseMetadata metadata() {
        return metadata;
    }

    /** Exposed for tests and for wiring into services that need the raw environment. */
    public Environment environment() {
        return environment;
    }

    static ReleaseMetadata resolve(Environment environment) {
        if (environment == null) {
            return ReleaseMetadata.unknown();
        }
        String sha = sanitizeToken(firstNonBlank(environment,
                "nexachat.build.sha",
                "NEXACHAT_BUILD_SHA",
                "SOURCE_COMMIT",
                "GITHUB_SHA",
                "RENDER_GIT_COMMIT",
                "VERCEL_GIT_COMMIT_SHA"));
        if (sha != null && sha.matches("[0-9a-fA-F]+")) {
            sha = sha.toLowerCase(Locale.ROOT);
        }
        String version = sanitizeToken(firstNonBlank(environment,
                "nexachat.build.version",
                "NEXACHAT_APP_VERSION",
                "NEXACHAT_BUILD_VERSION"));
        if (version == null) {
            version = sanitizeToken(packageImplementationVersion());
        }
        String builtAt = sanitizeTimestamp(firstNonBlank(environment,
                "nexachat.build.built-at",
                "nexachat.build.builtAt",
                "NEXACHAT_BUILD_BUILT_AT",
                "NEXACHAT_BUILD_TIME",
                "BUILD_TIMESTAMP",
                "IMAGE_BUILT_AT"));
        if (builtAt == null) {
            String epoch = firstNonBlank(environment, "SOURCE_DATE_EPOCH");
            if (epoch != null && epoch.matches("\\d{9,12}")) {
                try {
                    builtAt = Instant.ofEpochSecond(Long.parseLong(epoch)).toString();
                } catch (RuntimeException ignored) {
                    builtAt = null;
                }
            }
        }
        return new ReleaseMetadata(
                sha != null ? sha : UNKNOWN,
                version != null ? version : UNKNOWN,
                builtAt != null ? builtAt : UNKNOWN);
    }

    private static String firstNonBlank(Environment environment, String... keys) {
        for (String key : keys) {
            String value = environment.getProperty(key);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String packageImplementationVersion() {
        Package pkg = OpsReleaseMetadata.class.getPackage();
        return pkg == null ? null : pkg.getImplementationVersion();
    }

    static String sanitizeToken(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return SAFE_TOKEN.matcher(trimmed).matches() ? trimmed : null;
    }

    static String sanitizeTimestamp(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return SAFE_TIMESTAMP.matcher(trimmed).matches() ? trimmed : null;
    }
}
