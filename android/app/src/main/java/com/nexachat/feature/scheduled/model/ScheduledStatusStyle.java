package com.nexachat.feature.scheduled.model;

import androidx.annotation.NonNull;
/** Maps a scheduled row's lifecycle status to the tonal pill tone shown in the list. */
public final class ScheduledStatusStyle {

    public enum Tone {
        PENDING,
        NEUTRAL,
        ERROR
    }

    private ScheduledStatusStyle() {}

    @NonNull
    public static Tone toneFor(@NonNull ScheduledMessageStatus status) {
        switch (status) {
            case PENDING:
                return Tone.PENDING;
            case FAILED:
                return Tone.ERROR;
            case SENT:
            case CANCELED:
            default:
                return Tone.NEUTRAL;
        }
    }
}
