package com.nexachat.notification.policy;

import java.util.logging.Logger;
/**
 * Redacted decision log for device-token synchronization.
 *
 * <p>Every message carries a reason code only. Token values, user identifiers,
 * phone numbers, and exception messages are deliberately never logged, so the
 * output is safe to read from logcat on a real device.
 */
public final class DeviceTokenDiagnostics {

    private static final Logger LOGGER = Logger.getLogger("NexaChatDeviceToken");

    public static final String NO_SESSION = "NO_SESSION";
    public static final String FIREBASE_NOT_CONFIGURED = "FIREBASE_NOT_CONFIGURED";
    public static final String TOKEN_NULL = "TOKEN_NULL";
    public static final String TOKEN_BLANK = "TOKEN_BLANK";
    public static final String TOKEN_REFRESH_FAILED = "TOKEN_REFRESH_FAILED";
    public static final String PLAY_SERVICES_UNAVAILABLE = "PLAY_SERVICES_UNAVAILABLE";
    public static final String SESSION_INACTIVE = "SESSION_INACTIVE";
    public static final String PENDING_UNREGISTER_NO_SESSION = "PENDING_UNREGISTER_NO_SESSION";
    public static final String REGISTERED = "REGISTERED";
    public static final String UNREGISTERED = "UNREGISTERED";
    public static final String EXECUTOR_MISSING = "EXECUTOR_MISSING";
    public static final String TOKEN_CALLBACK_FAILED = "TOKEN_CALLBACK_FAILED";
    public static final String TOKEN_STORED_SESSION = "TOKEN_STORED_SESSION";
    public static final String TOKEN_STORED_NO_SESSION = "TOKEN_STORED_NO_SESSION";
    public static final String SESSION_AVAILABLE = "SESSION_AVAILABLE";
    public static final String SCHEDULE_FAILED = "SCHEDULE_FAILED";

    private DeviceTokenDiagnostics() { }

    public static void info(String reasonCode) {
        LOGGER.info("device-token-sync: " + reasonCode);
    }

    public static void warn(String reasonCode) {
        LOGGER.warning("device-token-sync: " + reasonCode);
    }

    /** Logs the HTTP status class (for example {@code HTTP_5XX}) without the body. */
    public static void warnHttp(int status) {
        LOGGER.warning("device-token-sync: HTTP_" + (status / 100) + "XX");
    }

    /** Logs only the exception family; messages can carry request details. */
    public static void warnError(Class<? extends Throwable> errorClass) {
        LOGGER.warning("device-token-sync: SYNC_ERROR_" + errorClass.getSimpleName());
    }
}
