package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;

/** A private photo is base64 JPEG in JSON. Never a public file path. */
public final class PersonalWallpaperDto {
    @Nullable public final String revision;
    @Nullable public final String preset;
    @Nullable public final String photo;

    public PersonalWallpaperDto(@Nullable String revision, @Nullable String preset, @Nullable String photo) {
        this.revision = revision;
        this.preset = preset;
        this.photo = photo;
    }
}
