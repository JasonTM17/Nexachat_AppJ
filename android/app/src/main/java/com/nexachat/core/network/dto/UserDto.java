package com.nexachat.core.network.dto;

import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import java.util.Objects;

/** Reflective Moshi bean. Absent JSON keeps the no-arg defaults. */
public final class UserDto {
    private final String id;
    private final String phone;
    private final String displayName;
    @Nullable private final String avatarUrl;
    @Nullable private final String email;
    @Nullable private final Boolean emailVerified;
    @Nullable private final Boolean passwordSet;
    /** Public profile text (V57); null = unset. */
    @Nullable private String bio;
    @Nullable private String coverUrl;

    public UserDto() {
        this(null, null, null, null, null, null, null);
    }

    public UserDto(@NonNull String id, @Nullable String phone, @NonNull String displayName, @Nullable String avatarUrl) {
        this(id, phone, displayName, avatarUrl, null, null, null);
    }

    public UserDto(
            @NonNull String id,
            @Nullable String phone,
            @NonNull String displayName,
            @Nullable String avatarUrl,
            @Nullable String email,
            @Nullable Boolean emailVerified) {
        this(id, phone, displayName, avatarUrl, email, emailVerified, null);
    }

    public UserDto(
            @NonNull String id,
            @Nullable String phone,
            @NonNull String displayName,
            @Nullable String avatarUrl,
            @Nullable String email,
            @Nullable Boolean emailVerified,
            @Nullable Boolean passwordSet) {
        this.id = id;
        this.phone = phone;
        this.displayName = displayName;
        this.avatarUrl = avatarUrl;
        this.email = email;
        this.emailVerified = emailVerified;
        this.passwordSet = passwordSet;
    }

    public UserDto(String id, String phone, String displayName) {
        this(id, phone, displayName, null);
    }

    /** Public profile text (V57); null = unset. */
    @Nullable public String getBio() {
        return bio == null || bio.isBlank() ? null : bio;
    }

    @NonNull public String getId() {
        return id;
    }

    @Nullable public String getPhone() {
        return phone;
    }

    @NonNull public String getDisplayName() {
        return displayName;
    }

    @Nullable public String getAvatarUrl() {
        return avatarUrl;
    }

    @Nullable
    public String getEmail() {
        return email;
    }

    @Nullable
    public Boolean getEmailVerified() {
        return emailVerified;
    }

    @Nullable
    public Boolean getPasswordSet() {
        return passwordSet;
    }

    /** When the field is absent on an older server, assume a password is set. */
    public boolean isPasswordSet() {
        return passwordSet == null || passwordSet;
    }

    public boolean hasVerifiedRecoveryEmail() {
        return email != null
                && !email.isEmpty()
                && Boolean.TRUE.equals(emailVerified);
    }

    @Nullable public String getCoverUrl() {
        return coverUrl == null || coverUrl.isBlank() ? null : coverUrl;
    }

    private UserDto copy(String name, String avatar, String recoveryEmail, Boolean verified,
                         String nextBio, String cover) {
        UserDto result = new UserDto(id, phone, name, avatar, recoveryEmail, verified, passwordSet);
        result.bio = nextBio;
        result.coverUrl = cover;
        return result;
    }

    public UserDto withCoverUrl(@Nullable String value) {
        return copy(displayName, avatarUrl, email, emailVerified, bio, value);
    }

    public UserDto withBio(@Nullable String value) {
        return copy(displayName, avatarUrl, email, emailVerified, value, coverUrl);
    }

    public UserDto withDisplayName(String displayName) {
        return copy(displayName, avatarUrl, email, emailVerified, bio, coverUrl);
    }

    public UserDto withAvatarUrl(String avatarUrl) {
        return copy(displayName, avatarUrl, email, emailVerified, bio, coverUrl);
    }

    public UserDto withRecoveryEmail(@Nullable String nextEmail, @Nullable Boolean verified) {
        return copy(displayName, avatarUrl, nextEmail, verified, bio, coverUrl);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof UserDto that)) {
            return false;
        }
        return Objects.equals(id, that.id)
                && Objects.equals(phone, that.phone)
                && Objects.equals(displayName, that.displayName)
                && Objects.equals(avatarUrl, that.avatarUrl)
                && Objects.equals(email, that.email)
                && Objects.equals(emailVerified, that.emailVerified)
                && Objects.equals(passwordSet, that.passwordSet)
                && Objects.equals(bio, that.bio)
                && Objects.equals(coverUrl, that.coverUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, phone, displayName, avatarUrl, email, emailVerified, passwordSet, bio, coverUrl);
    }
}
