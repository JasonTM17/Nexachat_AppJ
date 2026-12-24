package com.nexachat.feature.chat.live.dto;

import androidx.annotation.Nullable;
/** Reflective Moshi bean for the stop acknowledgement. */
public final class LiveLocationStopDto {
    @Nullable private final Boolean stopped;

    public LiveLocationStopDto() {
        this(null);
    }

    public LiveLocationStopDto(@Nullable Boolean stopped) {
        this.stopped = stopped;
    }

    @Nullable public Boolean getStopped() {
        return stopped;
    }
}
