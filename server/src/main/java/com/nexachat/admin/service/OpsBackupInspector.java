package com.nexachat.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.admin.config.AdminOpsProperties;
/**
 * Read-only inspection of a local/offsite backup manifest directory and an
 * optional restore-drill evidence file. Never exposes absolute host paths and
 * never throws: an unset, missing or unreadable location reports
 * {@code configured=false}/{@code status=UNKNOWN} so the ops endpoint stays up.
 *
 * <p>Expected layout: either the configured directory itself is one completed
 * bundle (contains {@code manifest.json} and {@code complete.marker}), or it
 * contains immediate bundle subdirectories with the same pair. Restore-drill
 * evidence is a small JSON file with {@code drilledAt} (ISO-8601 instant).
 */
@Component
public class OpsBackupInspector {

    public record RestoreDrillStatus(
            boolean configured,
            String status,
            Instant drilledAt,
            Long ageDays,
            boolean stale) {
    }

    public record BackupStatus(
            boolean configured,
            String status,
            String latestBundle,
            Instant latestManifestAt,
            Double ageHours,
            boolean stale,
            int staleAfterHours,
            RestoreDrillStatus restoreDrill,
            String detail) {
    }

    private final AdminOpsProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public OpsBackupInspector(AdminOpsProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, Clock.systemUTC());
    }

    OpsBackupInspector(AdminOpsProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public BackupStatus inspect() {
        int staleAfterHours = properties.backupStaleHours();
        RestoreDrillStatus drill = unknownDrill();
        try {
            String rawDir = properties.backupDir();
            if (rawDir == null || rawDir.isBlank()) {
                return new BackupStatus(false, "UNKNOWN", null, null, null, false,
                        staleAfterHours, drill, "not_configured");
            }
            Path dir = Path.of(rawDir);
            if (!Files.isDirectory(dir) || !Files.isReadable(dir)) {
                return new BackupStatus(false, "UNKNOWN", null, null, null, false,
                        staleAfterHours, drill, "unreadable_directory");
            }
            drill = inspectRestoreDrill(dir);
            List<BundleCandidate> bundles = findCompletedBundles(dir);
            if (bundles.isEmpty()) {
                return new BackupStatus(true, "MISSING", null, null, null, true,
                        staleAfterHours, drill, "no_complete_manifest");
            }
            BundleCandidate latest = null;
            for (BundleCandidate candidate : bundles) {
                if (latest == null || candidate.createdAt().isAfter(latest.createdAt())) {
                    latest = candidate;
                }
            }
            Instant now = clock.instant();
            double ageHours = Math.round(
                    Duration.between(latest.createdAt(), now).toMillis() / 36_000.0) / 100.0;
            if (ageHours < 0) {
                ageHours = 0.0;
            }
            boolean stale = ageHours > staleAfterHours;
            return new BackupStatus(true, stale ? "STALE" : "OK", latest.bundleName(),
                    latest.createdAt(), ageHours, stale, staleAfterHours, drill,
                    stale ? "manifest_older_than_threshold" : "fresh");
        } catch (RuntimeException e) {
            return new BackupStatus(false, "UNKNOWN", null, null, null, false,
                    staleAfterHours, drill, "inspection_failed");
        }
    }

    private record BundleCandidate(String bundleName, Instant createdAt) {
    }

    private List<BundleCandidate> findCompletedBundles(Path dir) {
        List<BundleCandidate> candidates = new ArrayList<>();
        BundleCandidate direct = readBundle(dir, dir.getFileName() == null
                ? "bundle" : dir.getFileName().toString());
        if (direct != null) {
            candidates.add(direct);
        }
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir)) {
            for (Path child : children) {
                if (!Files.isDirectory(child) || !Files.isReadable(child)) {
                    continue;
                }
                Path name = child.getFileName();
                if (name == null) {
                    continue;
                }
                String bundleName = name.toString();
                if (bundleName.startsWith(".")) {
                    continue;
                }
                BundleCandidate candidate = readBundle(child, bundleName);
                if (candidate != null) {
                    candidates.add(candidate);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Directory listing failed; keep any direct candidate already found.
        }
        return candidates;
    }

    private BundleCandidate readBundle(Path bundleDir, String bundleName) {
        try {
            Path manifest = bundleDir.resolve("manifest.json");
            Path marker = bundleDir.resolve("complete.marker");
            if (!Files.isRegularFile(manifest) || !Files.isRegularFile(marker)
                    || !Files.isReadable(manifest)) {
                return null;
            }
            JsonNode root = objectMapper.readTree(manifest.toFile());
            Instant createdAt = parseInstant(text(root, "created_at"));
            if (createdAt == null) {
                return null;
            }
            return new BundleCandidate(bundleName, createdAt);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private RestoreDrillStatus inspectRestoreDrill(Path backupDir) {
        String explicit = properties.restoreDrillFile();
        Path file;
        if (explicit != null && !explicit.isBlank()) {
            file = Path.of(explicit);
        } else {
            file = backupDir.resolve("restore-drill.json");
        }
        try {
            if (!Files.exists(file)) {
                return new RestoreDrillStatus(true, "ABSENT", null, null, false);
            }
            if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
                return new RestoreDrillStatus(true, "UNREADABLE", null, null, false);
            }
            JsonNode root = objectMapper.readTree(file.toFile());
            Instant drilledAt = parseInstant(firstText(root,
                    "drilledAt", "drilled_at", "restoredAt", "restored_at"));
            if (drilledAt == null) {
                return new RestoreDrillStatus(true, "INVALID", null, null, false);
            }
            long ageDays = Math.max(0L, Duration.between(drilledAt, clock.instant()).toDays());
            boolean stale = ageDays > properties.restoreDrillMaxAgeDays();
            return new RestoreDrillStatus(true, stale ? "STALE" : "OK", drilledAt,
                    ageDays, stale);
        } catch (IOException | RuntimeException e) {
            return new RestoreDrillStatus(true, "UNREADABLE", null, null, false);
        }
    }

    private static RestoreDrillStatus unknownDrill() {
        return new RestoreDrillStatus(false, "UNKNOWN", null, null, false);
    }

    private static String text(JsonNode root, String field) {
        if (root == null || !root.has(field) || root.get(field).isNull()) {
            return null;
        }
        JsonNode value = root.get(field);
        return value.isTextual() ? value.textValue().trim() : null;
    }

    private static String firstText(JsonNode root, String... fields) {
        for (String field : fields) {
            String value = text(root, field);
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(raw.trim()).toInstant();
            } catch (DateTimeParseException ignoredAgain) {
                return null;
            }
        }
    }
}
