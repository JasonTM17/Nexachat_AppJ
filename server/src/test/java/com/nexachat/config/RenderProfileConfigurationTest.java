package com.nexachat.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * Guards the Render Free runtime profile against settings that would keep the
 * Neon compute awake.
 *
 * <p>Render Free tolerates one always-on service, but Neon Free has a monthly
 * compute budget and suspends after five idle minutes. A setting here that
 * polls the database more often than that spends the budget without any user
 * traffic. The values are asserted straight from the YAML, without booting a
 * Spring context, so the check stays fast and cannot be masked by test
 * properties.
 *
 * <p>The scheduled-method audit covers every {@code @Scheduled} method in the
 * main sources: each interval must resolve through the render profile to at
 * least {@link #MIN_RENDER_INTERVAL_MS}, or the method must be listed in
 * {@link #SCHEDULE_ALLOWLIST} with the reason it cannot wake Neon.
 */
public class RenderProfileConfigurationTest {

    /** Neon suspends a free compute after five idle minutes. */
    private static final long NEON_SUSPEND_THRESHOLD_MS = 300_000L;

    /** Safety margin above the suspend threshold for every database-touching job. */
    private static final long MIN_RENDER_INTERVAL_MS = 360_000L;

    /**
     * Scheduled methods that legitimately resolve below
     * {@link #MIN_RENDER_INTERVAL_MS} on Render. Keys are {@code Class#method}.
     *
     * <p>Firebase beans do not exist on Render: {@code render.yaml} sets
     * {@code FIREBASE_REALTIME_ENABLED=false}, and every Firebase job bean is
     * behind {@code @Conditional(FirebaseRealtimeAvailableCondition)}, which
     * requires that flag and a database URL. The jobs therefore cannot wake
     * Neon even though their intervals are short when the bridge is enabled.
     *
     * <p>Reminders no longer use {@code @Scheduled}: they arm one timer for the
     * next due moment, bounded by {@code nexachat.reminders.max-idle-ms}, which
     * {@link #renderRemindersIdleLongerThanNeonsSuspendThreshold} checks.
     */
    private static final Map<String, String> SCHEDULE_ALLOWLIST = Map.of(
            "FirebaseCallStatusProjectionService#renewActiveCallProjections",
            "Firebase bridge is disabled on Render (FIREBASE_REALTIME_ENABLED=false), so the bean is absent",
            "FirebaseProjectionRetryQueue#retryDue",
            "Firebase bridge is disabled on Render (FIREBASE_REALTIME_ENABLED=false), so the bean is absent",
            "AlertScanQueue#drain",
            "Drains an in-memory queue only — an empty poll issues no SQL, so it cannot keep Neon awake",
            "ContentSafetyScanQueue#drain",
            "Drains an in-memory public-content scan queue only — an empty poll issues no SQL, so it cannot keep Neon awake",
            "StreakReminderJob#scheduledRun",
            "Hourly cron; returns before any SQL unless the reminder hour has arrived and the job is enabled",
            "LiveLocationService#scheduledSweep",
            "Expires in-memory live-location sessions and returns immediately when the feature is disabled, so it issues no SQL and cannot keep Neon awake",
            "QuotaStore#flushPending",
            "Flushes in-memory dirty quota deltas only — when no counter has pending deltas it issues zero SQL statements and cannot keep Neon awake");

    private static final String SCHEDULED_PREFIX = "@Scheduled";

    @Test
    public void renderHikariPoolReleasesEveryIdleConnection() throws IOException {
        PropertySource<?> render = renderProfile();

        assertThat(render.getProperty("spring.datasource.hikari.minimum-idle"))
                .as("minimum-idle: an idle connection keeps Neon awake")
                .isEqualTo(0);
        assertThat(render.getProperty("spring.datasource.hikari.idle-timeout"))
                .as("idle-timeout")
                .isInstanceOf(Integer.class)
                .satisfies(value -> assertThat((Integer) value)
                        .isLessThanOrEqualTo((int) NEON_SUSPEND_THRESHOLD_MS));
        assertThat(render.getProperty("spring.datasource.hikari.maximum-pool-size"))
                .as("maximum-pool-size")
                .isInstanceOf(Integer.class)
                .satisfies(value -> assertThat((Integer) value).isLessThanOrEqualTo(10));
    }

    @Test
    public void renderRemindersIdleLongerThanNeonsSuspendThreshold() throws IOException {
        assertThat(resolveIntervalMs(renderProfile(), "${nexachat.reminders.max-idle-ms:1000}"))
                .as("reminder safety re-check while no reminder is due")
                .isGreaterThanOrEqualTo(MIN_RENDER_INTERVAL_MS);
    }

    @Test
    public void renderBoundsConcurrentUploadBuffersToTheSmallHeap() throws IOException {
        assertThat(renderProfile().getProperty("nexachat.uploads.max-concurrent"))
                .as("uploads.max-concurrent: each buffers up to 25 MB on a 512 MB box")
                .isInstanceOf(Integer.class)
                .satisfies(value -> assertThat((Integer) value).isBetween(1, 2));
    }

    @Test
    public void renderSerializesImageVariantRendersAndKeepsBudgetsHeapBounded() throws IOException {
        assertThat(renderProfile().getProperty("nexachat.media.variants.max-concurrent-renders"))
                .as("Render renders one on-demand image variant at a time (0.1 CPU / 256 MB heap)")
                .isEqualTo(1);
        long heap256MiB = 256L * 1024 * 1024;
        long feed = com.nexachat.feed.service.FeedImageVariantService.heapAwareCacheBudget(
                heap256MiB,
                com.nexachat.feed.service.FeedImageVariantService.MAX_CACHE_BYTES_CAP,
                com.nexachat.feed.service.FeedImageVariantService.CACHE_HEAP_PERCENT);
        long avatars = com.nexachat.attachment.service.AvatarVariantService.heapAwareCacheBudget(
                heap256MiB,
                com.nexachat.attachment.service.AvatarVariantService.MAX_CACHE_BYTES_CAP,
                com.nexachat.attachment.service.AvatarVariantService.CACHE_HEAP_PERCENT);
        long notes = com.nexachat.notes.service.NotesImageVariantService.heapAwareCacheBudget(
                heap256MiB,
                com.nexachat.notes.service.NotesImageVariantService.MAX_CACHE_BYTES_CAP,
                com.nexachat.notes.service.NotesImageVariantService.CACHE_HEAP_PERCENT);
        assertThat(feed)
                .isEqualTo((long) (heap256MiB * 0.03))
                .isLessThan(64L * 1024 * 1024);
        assertThat(avatars)
                .isEqualTo((long) (heap256MiB * 0.02))
                .isLessThan(32L * 1024 * 1024);
        assertThat(notes).isEqualTo(avatars);
        // Combined variant caches on Render's 256 MB heap stay within 7% of heap (~18 MiB),
        // not the fixed 64+32+32 = 128 MiB cap.
        assertThat(feed + avatars + notes).isLessThanOrEqualTo((long) (heap256MiB * 0.07));
    }

    @Test
    public void renderBackgroundJobsRunLessOftenThanNeonsSuspendThreshold() throws IOException {
        PropertySource<?> render = renderProfile();

        assertThat(resolveIntervalMs(render, "${nexachat.rag.index.backfill-interval-ms:60000}"))
                .as("RAG index backfill interval")
                .isGreaterThanOrEqualTo(MIN_RENDER_INTERVAL_MS);
        assertThat(resolveIntervalMs(render, "${nexachat.auth.refresh-replay.cleanup-interval-ms:60000}"))
                .as("refresh-replay cleanup interval")
                .isGreaterThanOrEqualTo(MIN_RENDER_INTERVAL_MS);
        assertThat(resolveIntervalMs(render, "${nexachat.firebase.projection.lease-sweep-interval-ms:60000}"))
                .as("Firebase lease garbage-collection interval")
                .isEqualTo(1_800_000L);
    }

    @Test
    public void everyScheduledMethodIsSlowOnRenderOrExplicitlyAllowlisted() throws IOException {
        List<ScheduledMethod> discovered = discoverScheduledMethods();
        assertThat(discovered)
                .as("the source scan must find the known scheduled methods")
                .hasSizeGreaterThanOrEqualTo(8);

        PropertySource<?> render = renderProfile();
        Map<String, String> seen = new LinkedHashMap<>();
        for (ScheduledMethod method : discovered) {
            assertThat(seen.put(method.id(), method.file()))
                    .as("duplicate scheduled method %s", method.id())
                    .isNull();

            if (method.hasUnresolvableSchedule()) {
                assertThat(SCHEDULE_ALLOWLIST)
                        .as("%s uses %s, which has no millisecond interval; add it to the allowlist "
                                + "with a reason", method.id(), method.schedule())
                        .containsKey(method.id());
                continue;
            }

            long intervalMs = resolveIntervalMs(render, method.schedule());
            if (intervalMs >= MIN_RENDER_INTERVAL_MS) {
                continue;
            }
            assertThat(SCHEDULE_ALLOWLIST)
                    .as("%s runs every %d ms on Render, below the %d ms bound; either raise it in "
                                    + "application-render.yml or allowlist it with a reason",
                            method.id(), intervalMs, MIN_RENDER_INTERVAL_MS)
                    .containsKey(method.id());
        }

        assertThat(SCHEDULE_ALLOWLIST.keySet())
                .as("stale allowlist entries (method missing or renamed)")
                .isSubsetOf(seen.keySet());
        SCHEDULE_ALLOWLIST.forEach((id, reason) ->
                assertThat(reason).as("allowlist reason for %s", id).isNotBlank());
    }

    @Test
    public void renderUsesSharedAzureBlobStorage() throws IOException {
        record Service(String name, List<Map<String, String>> envVars) {}

        PropertySource<?> blueprint = new YamlPropertySourceLoader()
                .load("blueprint", new FileSystemResource(locateRepositoryRoot().resolve("render.yaml")))
                .get(0);
        List<Service> services = new Binder(ConfigurationPropertySources.from(blueprint))
                .bind("services", Bindable.listOf(Service.class)).get();
        List<Map<String, String>> env = services.stream()
                .filter(service -> "nexachat-api".equals(service.name()))
                .findFirst().orElseThrow().envVars();
        Map<String, Map<String, String>> storage = env.stream()
                .filter(entry -> entry.get("key").startsWith("NEXACHAT_STORAGE_"))
                .collect(Collectors.toMap(entry -> entry.get("key"), entry -> entry));

        assertThat(storage.get("NEXACHAT_STORAGE_PROVIDER").get("value")).isEqualTo("azure");
        assertThat(storage.keySet()).containsExactlyInAnyOrder("NEXACHAT_STORAGE_PROVIDER",
                "NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME", "NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY",
                "NEXACHAT_STORAGE_AZURE_CONTAINER");
        storage.forEach((name, entry) -> {
            if (name.startsWith("NEXACHAT_STORAGE_AZURE_")) {
                assertThat(entry.keySet()).as(name).containsExactlyInAnyOrder("key", "sync");
                assertThat(entry.get("sync")).as(name).isEqualTo("false");
            }
        });
    }

    @Test
    public void firebaseRealtimeBridgeIsOffByDefaultAndOnRender() throws IOException {
        PropertySource<?> application = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .get(0);

        // The Firebase jobs are allowlisted because their beans are absent; that
        // is only true while the bridge opt-in defaults to false in every
        // profile that does not explicitly enable it.
        assertThat(application.getProperty("nexachat.firebase.realtime-enabled"))
                .isEqualTo("${FIREBASE_REALTIME_ENABLED:false}");
        assertThat(renderProfile().getProperty("nexachat.firebase.realtime-enabled"))
                .as("the render profile must not opt the Firebase bridge in")
                .isNull();
        assertThat(renderYaml())
                .as("render.yaml must keep FIREBASE_REALTIME_ENABLED=false")
                .containsPattern("key:\\s*FIREBASE_REALTIME_ENABLED\\s*\\n\\s*value:\\s*\"false\"");
    }

    private static String renderYaml() throws IOException {
        Path repositoryRoot = locateRepositoryRoot();
        return Files.readString(repositoryRoot.resolve("render.yaml"), StandardCharsets.UTF_8);
    }

    private static Path locateRepositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 4 && current != null; depth++) {
            Path candidate = current.resolve("render.yaml");
            if (Files.isRegularFile(candidate)) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Could not locate render.yaml from "
                + System.getProperty("user.dir"));
    }

    private static PropertySource<?> renderProfile() throws IOException {
        return new YamlPropertySourceLoader()
                .load("render", new ClassPathResource("application-render.yml"))
                .get(0);
    }

    /**
     * Resolves one scheduling expression to milliseconds. Quoted placeholders
     * are resolved against the render profile first and fall back to their
     * inline default, exactly as Spring does.
     */
    private static long resolveIntervalMs(PropertySource<?> render, String expression) {
        String value = expression;
        if (value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.startsWith("${") && value.endsWith("}")) {
            String body = value.substring(2, value.length() - 1);
            int separator = body.indexOf(':');
            String key = separator < 0 ? body : body.substring(0, separator);
            Object configured = render.getProperty(key);
            if (configured != null) {
                value = configured.toString();
            } else if (separator >= 0) {
                value = body.substring(separator + 1);
            } else {
                throw new AssertionError("Scheduling placeholder " + expression
                        + " has no render value and no default");
            }
        }
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException exception) {
            throw new AssertionError("Scheduling expression " + expression
                    + " does not resolve to a millisecond interval: " + value, exception);
        }
    }

    private static List<ScheduledMethod> discoverScheduledMethods() throws IOException {
        Path sources = mainSourcesRoot();
        List<ScheduledMethod> methods = new ArrayList<>();
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                String className = file.getFileName().toString().replaceFirst("\\.java$", "");
                methods.addAll(parseScheduledMethods(source, className, file));
            }
        }
        return methods;
    }

    private static Path mainSourcesRoot() {
        Path moduleRelative = Path.of("src", "main", "java");
        if (Files.isDirectory(moduleRelative)) {
            return moduleRelative;
        }
        Path repositoryRelative = Path.of("server", "src", "main", "java");
        if (Files.isDirectory(repositoryRelative)) {
            return repositoryRelative;
        }
        throw new IllegalStateException("Could not locate the server main sources from "
                + System.getProperty("user.dir"));
    }

    private static List<ScheduledMethod> parseScheduledMethods(String source, String className, Path file) {
        List<ScheduledMethod> methods = new ArrayList<>();
        int cursor = 0;
        while ((cursor = source.indexOf(SCHEDULED_PREFIX, cursor)) >= 0) {
            int annotationStart = cursor;
            cursor = annotationStart + SCHEDULED_PREFIX.length();
            if (!startsWithAnnotation(source, annotationStart)) {
                continue;
            }
            int open = skipWhitespace(source, cursor);
            if (open >= source.length() || source.charAt(open) != '(') {
                continue;
            }
            int close = closingParenthesis(source, open);
            String body = source.substring(open + 1, close);
            String methodName = methodNameAfter(source, close + 1);
            String externalId = className + "#" + methodName;
            methods.add(interpretingSchedule(externalId, file.toString(), body));
            cursor = close + 1;
        }
        return methods;
    }

    /** {@code @Scheduled} in Javadoc or a comment does not start a line. */
    private static boolean startsWithAnnotation(String source, int annotationStart) {
        int lineStart = source.lastIndexOf('\n', annotationStart) + 1;
        return source.substring(lineStart, annotationStart).isBlank();
    }

    private static int skipWhitespace(String source, int index) {
        int current = index;
        while (current < source.length() && Character.isWhitespace(source.charAt(current))) {
            current++;
        }
        return current;
    }

    private static int closingParenthesis(String source, int open) {
        int depth = 0;
        boolean inString = false;
        boolean inCharacter = false;
        boolean escaped = false;
        for (int index = open; index < source.length(); index++) {
            char character = source.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (inString || inCharacter) {
                if (character == '\\') {
                    escaped = true;
                } else if (inString && character == '"') {
                    inString = false;
                } else if (inCharacter && character == '\'') {
                    inCharacter = false;
                }
                continue;
            }
            if (character == '"') {
                inString = true;
            } else if (character == '\'') {
                inCharacter = true;
            } else if (character == '(') {
                depth++;
            } else if (character == ')' && --depth == 0) {
                return index;
            }
        }
        throw new IllegalStateException("Unbalanced @Scheduled annotation starting at offset " + open);
    }

    private static String methodNameAfter(String source, int index) {
        int position = skipAnnotationsAndWhitespace(source, index);
        int paren = source.indexOf('(', position);
        if (paren < 0) {
            throw new IllegalStateException("Could not find the method after @Scheduled: "
                    + source.substring(position, Math.min(position + 80, source.length())));
        }
        Matcher signature = Pattern.compile(
                        "([A-Za-z_$][A-Za-z0-9_$]*)\\s*$")
                .matcher(source.substring(position, paren));
        if (!signature.find()) {
            throw new IllegalStateException("Could not read the method name in: "
                    + source.substring(position, Math.min(position + 120, source.length())));
        }
        return signature.group(1);
    }

    private static int skipAnnotationsAndWhitespace(String source, int from) {
        int index = from;
        while (true) {
            index = skipWhitespace(source, index);
            if (index >= source.length() || source.charAt(index) != '@') {
                return index;
            }
            index++;
            while (index < source.length()
                    && (Character.isLetterOrDigit(source.charAt(index))
                    || source.charAt(index) == '.' || source.charAt(index) == '_')) {
                index++;
            }
            int open = skipWhitespace(source, index);
            index = (open < source.length() && source.charAt(open) == '(')
                    ? closingParenthesis(source, open) + 1
                    : open;
        }
    }

    /**
     * Reads the attribute that defines the primary interval. {@code fixedRate}
     * and {@code fixedDelay} constants are not resolved here: they have no
     * literal interval to check, so the audit requires an explicit allowlist
     * entry for them.
     */
    private static ScheduledMethod interpretingSchedule(String id, String file, String annotationBody) {
        Map<String, String> attributes = splitAttributes(annotationBody);
        for (String name : List.of("fixedDelayString", "fixedRateString", "fixedDelay", "fixedRate")) {
            String value = attributes.get(name);
            if (value == null) {
                continue;
            }
            if (value.startsWith("\"") && value.endsWith("\"")
                    && value.contains("${")) {
                return new ScheduledMethod(id, file, value, false);
            }
            if (value.matches("\\d+")) {
                return new ScheduledMethod(id, file, value, false);
            }
            return new ScheduledMethod(id, file, name + "=" + value, true);
        }
        if (attributes.containsKey("cron")) {
            return new ScheduledMethod(id, file, "cron=" + attributes.get("cron"), true);
        }
        throw new IllegalStateException(id + " has an @Scheduled annotation without a schedule: "
                + annotationBody.strip());
    }

    private static Map<String, String> splitAttributes(String body) {
        Map<String, String> attributes = new LinkedHashMap<>();
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        StringBuilder current = new StringBuilder();
        for (int index = 0; index < body.length(); index++) {
            char character = body.charAt(index);
            if (escaped) {
                current.append(character);
                escaped = false;
                continue;
            }
            if (inString) {
                current.append(character);
                if (character == '\\') {
                    escaped = true;
                } else if (character == '"') {
                    inString = false;
                }
                continue;
            }
            if (character == '"') {
                inString = true;
                current.append(character);
            } else if (character == '(' || character == '{') {
                depth++;
                current.append(character);
            } else if (character == ')' || character == '}') {
                depth--;
                current.append(character);
            } else if (character == ',' && depth == 0) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(character);
            }
        }
        if (!current.isEmpty()) {
            parts.add(current.toString());
        }
        for (String part : parts) {
            int equals = part.indexOf('=');
            if (equals < 0) {
                continue;
            }
            attributes.put(part.substring(0, equals).strip(), part.substring(equals + 1).strip());
        }
        return attributes;
    }

    private record ScheduledMethod(String id, String file, String schedule, boolean unresolvable) {

        public boolean hasUnresolvableSchedule() {
            return unresolvable;
        }
    }
}
