package com.nexachat.feature.reminder.model;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import com.nexachat.R;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;
import com.nexachat.feature.reminder.repository.ReminderRepository;
/** Localized reminder labels and failure copy. */
public final class ReminderText {

    private ReminderText() { }

    @NonNull
    public static String dateTime(@NonNull Context context, @NonNull Instant instant) {
        DateFormat format = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM, DateFormat.SHORT,
                context.getResources().getConfiguration().getLocales().get(0));
        return format.format(Date.from(instant));
    }

    @NonNull
    public static String dateOnly(@NonNull Context context, @NonNull Instant instant) {
        return android.text.format.DateFormat.getMediumDateFormat(context).format(Date.from(instant));
    }

    @NonNull
    public static String compactDate(@NonNull Context context, @NonNull Instant instant) {
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        String pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yyyyMd");
        return new SimpleDateFormat(pattern, locale).format(Date.from(instant));
    }

    @NonNull
    public static String timeOnly(@NonNull Context context, @NonNull Instant instant) {
        return android.text.format.DateFormat.getTimeFormat(context).format(Date.from(instant));
    }

    @StringRes
    public static int repeatLabel(@NonNull ReminderRepeat repeat) {
        switch (repeat) {
            case DAILY:
                return R.string.reminder_repeat_daily;
            case WEEKLY:
                return R.string.reminder_repeat_weekly;
            case MONTHLY:
                return R.string.reminder_repeat_monthly;
            default:
                return R.string.reminder_repeat_none;
        }
    }

    @StringRes
    public static int loadError(@NonNull ReminderRepository.Failure failure) {
        switch (failure) {
            case OFFLINE:
                return R.string.error_network;
            case NOT_MEMBER:
            case FORBIDDEN:
                return R.string.reminder_error_not_member;
            case NOT_ADMIN:
                return R.string.reminder_error_not_admin;
            case NOT_FOUND:
                return R.string.reminder_error_not_found;
            case RATE_LIMITED:
                return R.string.error_rate_limited;
            case VALIDATION:
                return R.string.reminder_error_validation;
            case LIMIT:
                return R.string.reminder_error_limit;
            default:
                return R.string.reminder_error;
        }
    }

    @StringRes
    public static int editorError(@NonNull ReminderEditorError error) {
        switch (error) {
            case TITLE_REQUIRED:
                return R.string.reminder_error_title_required;
            case TITLE_TOO_LONG:
                return R.string.reminder_error_title_too_long;
            case TIME_REQUIRED:
                return R.string.reminder_error_time_required;
            case TIME_NOT_FUTURE:
                return R.string.reminder_error_time_past;
            case TIME_TOO_FAR:
                return R.string.reminder_error_time_too_far;
            case NOT_MEMBER:
                return R.string.reminder_error_not_member;
            case NOT_ADMIN:
                return R.string.reminder_error_not_admin;
            case FORBIDDEN:
                return R.string.reminder_error_forbidden;
            case NOT_FOUND:
                return R.string.reminder_error_not_found;
            case VALIDATION:
                return R.string.reminder_error_validation;
            case LIMIT:
                return R.string.reminder_error_limit;
            case RATE_LIMITED:
                return R.string.error_rate_limited;
            case CONFLICT:
                return R.string.reminder_error_conflict;
            case OFFLINE:
                return R.string.error_network;
            default:
                return R.string.reminder_error;
        }
    }
}
