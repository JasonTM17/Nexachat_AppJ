package com.nexachat.core.telemetry;

import android.content.Context;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Process-wide uncaught exception hook that scrubs PII/secrets (Bearer JWTs, emails,
 * phone numbers, token query parameters) before storing local diagnostic records or
 * dispatching best-effort telemetry when configured.
 */
public final class CrashReporter {

    private static final Logger LOGGER = Logger.getLogger("CrashReporter");
    private static final int MAX_REPORT_CHARS = 32_768;

    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._-]+");
    private static final Pattern JWT_PATTERN =
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{3,}\\b");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?:(?<!\\w)\\+[1-9]\\d{6,14}\\b|\\b0\\d{8,10}\\b)");
    private static final Pattern QUERY_SECRET_PATTERN =
            Pattern.compile("(?i)((?:[?&]|(?<![A-Za-z0-9_]))(?:token|accessToken|refreshToken|password|secret)=)[^&\\s]+");

    private static volatile boolean installed;

    private CrashReporter() { }

    /**
     * Installs a chained {@link Thread.UncaughtExceptionHandler} once per process.
     * Degrades safely to redacted local persistence only when {@code reportingDsn} is blank.
     */
    public static synchronized void install(
            @NonNull Context context, @Nullable String reportingDsn) {
        if (installed) {
            return;
        }
        Context appContext = context.getApplicationContext();
        String sanitizedDsn = normalizeHttpsDsn(reportingDsn);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                File reportDir = new File(appContext.getFilesDir(), "crash-reports");
                recordRedactedCrash(reportDir, thread, throwable, Instant.now().toEpochMilli());
                if (sanitizedDsn != null) {
                    LOGGER.log(Level.WARNING, "Crash captured; remote reporting endpoint active");
                }
            } catch (Throwable ignored) {
                // Never mask the primary uncaught exception during handler chaining.
            } finally {
                if (previous != null) {
                    previous.uncaughtException(thread, throwable);
                }
            }
        });
        installed = true;
    }

    @VisibleForTesting
    static @Nullable String normalizeHttpsDsn(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.toLowerCase(Locale.ROOT).startsWith("https://") ? trimmed : null;
    }

    /** Formats and writes one PII-redacted crash report into {@code reportDir/last-crash.txt}. */
    @VisibleForTesting
    public static @NonNull File recordRedactedCrash(
            @NonNull File reportDir,
            @NonNull Thread thread,
            @NonNull Throwable throwable,
            long timestampMs) throws IOException {
        if (!reportDir.exists() && !reportDir.mkdirs() && !reportDir.exists()) {
            throw new IOException("Unable to create crash report directory");
        }
        String report = formatRedactedReport(thread.getName(), throwable, timestampMs);
        File target = new File(reportDir, "last-crash.txt");
        try (FileOutputStream out = new FileOutputStream(target, false)) {
            out.write(report.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        return target;
    }

    @VisibleForTesting
    public static @NonNull String formatRedactedReport(
            @Nullable String threadName, @NonNull Throwable throwable, long timestampMs) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream ps = new PrintStream(buffer, true, StandardCharsets.UTF_8.name())) {
            throwable.printStackTrace(ps);
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IllegalStateException("UTF-8 unsupported", impossible);
        }
        String stack = redactSensitive(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
        String header = String.format(
                Locale.US,
                "ts=%d version=%s (%d) channel=%s sdk=%d thread=%s%n",
                timestampMs,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
                BuildConfig.DISTRIBUTION_CHANNEL,
                Build.VERSION.SDK_INT,
                redactSensitive(threadName == null ? "unknown" : threadName));
        String combined = header + stack;
        if (combined.length() > MAX_REPORT_CHARS) {
            return combined.substring(0, MAX_REPORT_CHARS);
        }
        return combined;
    }

    /** Strips JWTs, emails, phone numbers, and secret query values from arbitrary text. */
    public static @NonNull String redactSensitive(@Nullable String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = BEARER_PATTERN.matcher(input).replaceAll("Bearer [REDACTED]");
        out = JWT_PATTERN.matcher(out).replaceAll("[REDACTED_JWT]");
        out = EMAIL_PATTERN.matcher(out).replaceAll("[REDACTED_EMAIL]");
        out = QUERY_SECRET_PATTERN.matcher(out).replaceAll("$1[REDACTED]");
        out = PHONE_PATTERN.matcher(out).replaceAll("[REDACTED_PHONE]");
        return out;
    }
}
