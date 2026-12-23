package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;

/** Social runtime flags and optional self-hosted app update metadata from {@code GET /api/social/v1/config}. */
public final class FeedSocialConfigDto {
    @Nullable private final Boolean webEnabled;
    @Nullable private final Boolean videoUploadsEnabled;
    @Nullable private final Boolean mapsEnabled;
    @Nullable private final AppUpdateDto appUpdate;

    public static final class AppUpdateDto {
        @Nullable private final Integer latestVersionCode;
        @Nullable private final String latestVersionName;
        @Nullable private final Integer minSupportedVersionCode;
        @Nullable private final String releasedAt;
        @Nullable private final Integer gracePeriodDays;
        @Nullable private final String apkUrl;
        @Nullable private final String sha256;
        @Nullable private final String releaseNotes;

        public AppUpdateDto() {
            this(null, null, null, null, null, null, null, null);
        }

        public AppUpdateDto(
                @Nullable Integer latestVersionCode,
                @Nullable String latestVersionName,
                @Nullable Integer minSupportedVersionCode,
                @Nullable String releasedAt,
                @Nullable Integer gracePeriodDays,
                @Nullable String apkUrl,
                @Nullable String sha256,
                @Nullable String releaseNotes) {
            this.latestVersionCode = latestVersionCode;
            this.latestVersionName = latestVersionName;
            this.minSupportedVersionCode = minSupportedVersionCode;
            this.releasedAt = releasedAt;
            this.gracePeriodDays = gracePeriodDays;
            this.apkUrl = apkUrl;
            this.sha256 = sha256;
            this.releaseNotes = releaseNotes;
        }

        @Nullable public Integer getLatestVersionCode() { return latestVersionCode; }

        @Nullable public String getLatestVersionName() { return latestVersionName; }

        @Nullable public Integer getMinSupportedVersionCode() { return minSupportedVersionCode; }

        @Nullable public String getReleasedAt() { return releasedAt; }

        @Nullable public Integer getGracePeriodDays() { return gracePeriodDays; }

        @Nullable public String getApkUrl() { return apkUrl; }

        @Nullable public String getSha256() { return sha256; }

        @Nullable public String getReleaseNotes() { return releaseNotes; }
    }

    public FeedSocialConfigDto() {
        this(null, null, null, null);
    }

    public FeedSocialConfigDto(
            @Nullable Boolean webEnabled,
            @Nullable Boolean videoUploadsEnabled,
            @Nullable Boolean mapsEnabled) {
        this(webEnabled, videoUploadsEnabled, mapsEnabled, null);
    }

    public FeedSocialConfigDto(
            @Nullable Boolean webEnabled,
            @Nullable Boolean videoUploadsEnabled,
            @Nullable Boolean mapsEnabled,
            @Nullable AppUpdateDto appUpdate) {
        this.webEnabled = webEnabled;
        this.videoUploadsEnabled = videoUploadsEnabled;
        this.mapsEnabled = mapsEnabled;
        this.appUpdate = appUpdate;
    }

    public boolean isWebEnabled() { return Boolean.TRUE.equals(webEnabled); }

    public boolean isVideoUploadsEnabled() { return Boolean.TRUE.equals(videoUploadsEnabled); }

    public boolean isMapsEnabled() { return Boolean.TRUE.equals(mapsEnabled); }

    @Nullable public AppUpdateDto getAppUpdate() { return appUpdate; }
}
