package com.nexachat.social.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.mail.model.AnnouncementEmailCategory;
import com.nexachat.user.entity.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import com.nexachat.social.config.AppUpdateProperties;
import com.nexachat.social.event.AnnouncementPublishedEvent;
/**
 * Runtime feature switches for the web Social surface plus the one bilingual
 * live announcement, backed by the singleton {@code social_settings} row.
 *
 * <p>There is deliberately no cache: a flag flip must take effect on the next
 * request, and the row is a single indexed read. {@code web_enabled} gates
 * only the {@code /api/social/v1} alias through {@link SocialFeatureInterceptor};
 * the legacy {@code /api/v1/feed} routes used by Android never consult it.
 * {@code video_uploads_enabled} gates new video uploads and new video binds
 * on both aliases. The independent short-video visibility setting applies to
 * reads of published clips without removing files or changing upload admission.</p>
 *
 * <p>Every mutation is a conditional {@code UPDATE ... WHERE revision = ?} so
 * concurrent editors cannot overwrite each other, and writes one audit row in
 * the same transaction — a change that cannot be audited does not commit.
 * Audit details carry the flag values and the new revision only, never the
 * announcement copy.</p>
 */
@Service
public class SocialSettingsService {

    public static final int MAX_TITLE_LENGTH = 100;
    public static final int MAX_BODY_LENGTH = 500;

    /** Bilingual plain-text announcement copy. */
    public record Announcement(String titleVi, String bodyVi, String titleEn, String bodyEn) {
    }

    /** Self-hosted Android APK upgrade metadata and 15-day grace window policy. */
    public record AppUpdateInfo(
            int latestVersionCode,
            String latestVersionName,
            int minSupportedVersionCode,
            String releasedAt,
            int gracePeriodDays,
            String apkUrl,
            String sha256,
            String releaseNotes) {
    }

    /** The anonymous bootstrap projection: no revisions, drafts, or identities. */
    public record PublicConfig(boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                               Announcement announcement, String googleWebClientId, boolean mapsEnabled,
                               AppUpdateInfo appUpdate, String webPushPublicKey) {
        public PublicConfig(boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                            Announcement announcement) {
            this(webEnabled, videoUploadsEnabled, shortVideosVisible, announcement, null, false, null, null);
        }

        public PublicConfig(boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                            Announcement announcement, String googleWebClientId) {
            this(webEnabled, videoUploadsEnabled, shortVideosVisible, announcement, googleWebClientId, false, null, null);
        }

        public PublicConfig(boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                            Announcement announcement, String googleWebClientId, boolean mapsEnabled) {
            this(webEnabled, videoUploadsEnabled, shortVideosVisible, announcement, googleWebClientId, mapsEnabled, null, null);
        }

        public PublicConfig(boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                            Announcement announcement, String googleWebClientId, boolean mapsEnabled,
                            AppUpdateInfo appUpdate) {
            this(webEnabled, videoUploadsEnabled, shortVideosVisible, announcement, googleWebClientId, mapsEnabled, appUpdate, null);
        }
    }

    /** The full admin view: concurrency token, effective flags, draft and live copy. */
    public record AdminState(long revision, boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                             Announcement draft, Announcement published, Instant publishedAt) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final AdminAuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final @Nullable AppUpdateProperties appUpdateProperties;
    private final @Nullable AppUpdateStateService appUpdateState;
    private final AdminAuthorityService authority;

    public SocialSettingsService(JdbcTemplate jdbcTemplate,
                                 AdminAuditService auditService,
                                 ApplicationEventPublisher eventPublisher,
                                 @Nullable AppUpdateProperties appUpdateProperties,
                                 AdminAuthorityService authority) {
        this(jdbcTemplate, auditService, eventPublisher, appUpdateProperties, null, authority);
    }

    @Autowired
    public SocialSettingsService(JdbcTemplate jdbcTemplate,
                                 AdminAuditService auditService,
                                 ApplicationEventPublisher eventPublisher,
                                 @Nullable AppUpdateProperties appUpdateProperties,
                                 @Nullable AppUpdateStateService appUpdateState,
                                 AdminAuthorityService authority) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.appUpdateProperties = appUpdateProperties;
        this.appUpdateState = appUpdateState;
        this.authority = authority;
    }

    /** What the public page may bootstrap with; {@code videoUploadsEnabled} is masked off when the web surface is. */
    @Transactional(readOnly = true)
    public PublicConfig publicConfig() {
        SettingsRow row = requireRow();
        return new PublicConfig(row.webEnabled(),
                row.webEnabled() && row.videoUploadsEnabled(),
                row.webEnabled() && row.shortVideosVisible(),
                row.published());
    }

    /** Whether the {@code /api/social/v1} alias currently serves requests. */
    public boolean isWebEnabled() {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT web_enabled FROM social_settings WHERE id = 1", Boolean.class));
    }

    /** Whether new video uploads/binds are currently admitted on either alias. */
    public boolean isVideoUploadsEnabled() {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT video_uploads_enabled FROM social_settings WHERE id = 1", Boolean.class));
    }

    /** Full staff view including the optimistic-concurrency token. */
    @Transactional(readOnly = true)
    public AdminState adminState() {
        return requireRow().toAdminState();
    }

    /**
     * Non-locking pre-check for controllers that redeem a single-use
     * {@code SOCIAL_SETTINGS} step-up token: a stale {@code expectedRevision}
     * answers 409 before the token is spent. The mutation itself re-checks the
     * revision atomically in its conditional {@code UPDATE}.
     */
    @Transactional(readOnly = true)
    public void requireRevision(long expectedRevision) {
        if (requireRow().revision() != expectedRevision) {
            throw conflict();
        }
    }

    /**
     * Non-locking publish pre-check: stale revision (409), missing draft (400)
     * and unsupported {@code emailCategory} (400) are refused before the
     * step-up token is redeemed. {@link #publish} re-validates all three
     * inside the mutation transaction.
     */
    @Transactional(readOnly = true)
    public void requirePublishable(long expectedRevision, @Nullable String emailCategory) {
        // Same order as publish(...): unsupported category, then revision, then draft.
        if (emailCategory != null && !emailCategory.isBlank()) {
            AnnouncementEmailCategory.parseOrDefault(emailCategory);
        }
        SettingsRow current = requireRow();
        if (current.revision() != expectedRevision) {
            throw conflict();
        }
        if (current.draft() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No draft to publish");
        }
    }

    /**
     * Writes the runtime switches atomically. An older form without the clip
     * visibility field preserves the saved value.
     */
    @Transactional
    public AdminState updateFlags(long expectedRevision, boolean webEnabled, boolean videoUploadsEnabled,
                                  Boolean shortVideosVisible, UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        int updated = jdbcTemplate.update("""
                UPDATE social_settings
                SET web_enabled = ?, video_uploads_enabled = ?,
                    short_videos_visible = COALESCE(?, short_videos_visible),
                    revision = revision + 1, updated_at = now()
                WHERE id = 1 AND revision = ?
                """, webEnabled, videoUploadsEnabled, shortVideosVisible, expectedRevision);
        requireUpdated(updated);
        AdminState state = requireRow().toAdminState();
        auditService.record(actorId, liveRole, "SOCIAL_FLAGS_UPDATE", "social_settings", "1",
                null, Map.of("webEnabled", webEnabled, "videoUploadsEnabled", videoUploadsEnabled,
                        "shortVideosVisible", state.shortVideosVisible(), "revision", state.revision()), ip);
        return state;
    }

    /** Saves the editable draft; the live announcement is untouched. */
    @Transactional
    public AdminState saveDraft(long expectedRevision, String titleVi, String bodyVi,
                                String titleEn, String bodyEn,
                                UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        Announcement draft = validated(titleVi, bodyVi, titleEn, bodyEn);
        int updated = jdbcTemplate.update("""
                UPDATE social_settings
                SET draft_title_vi = ?, draft_body_vi = ?, draft_title_en = ?, draft_body_en = ?,
                    revision = revision + 1, updated_at = now()
                WHERE id = 1 AND revision = ?
                """, draft.titleVi(), draft.bodyVi(), draft.titleEn(), draft.bodyEn(), expectedRevision);
        requireUpdated(updated);
        long newRevision = expectedRevision + 1;
        auditService.record(actorId, liveRole, "SOCIAL_CMS_DRAFT_SAVE", "social_settings", "1",
                null, Map.of("revision", newRevision), ip);
        return requireRow().toAdminState();
    }

    /** Copies the current draft onto the live announcement in one conditional update and notifies users by email. */
    @Transactional
    public AdminState publish(long expectedRevision, UUID actorId, User.Role actorRole, String ip) {
        return publish(expectedRevision, true, null, actorId, actorRole, ip);
    }

    /**
     * Copies the current draft onto the live announcement in one conditional update.
     * When {@code sendEmail} is true, schedules an asynchronous bilingual email broadcast
     * to active verified-email recipients after commit.
     */
    @Transactional
    public AdminState publish(long expectedRevision, boolean sendEmail, @Nullable String emailCategory,
                              UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        if (emailCategory != null && !emailCategory.isBlank()) {
            AnnouncementEmailCategory.parseOrDefault(emailCategory);
        }
        int updated = jdbcTemplate.update("""
                UPDATE social_settings
                SET published_title_vi = draft_title_vi, published_body_vi = draft_body_vi,
                    published_title_en = draft_title_en, published_body_en = draft_body_en,
                    published_at = now(), revision = revision + 1, updated_at = now()
                WHERE id = 1 AND revision = ? AND draft_title_vi IS NOT NULL
                """, expectedRevision);
        if (updated == 0) {
            SettingsRow current = requireRow();
            if (current.revision() != expectedRevision) {
                throw conflict();
            }
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No draft to publish");
        }
        long newRevision = expectedRevision + 1;
        auditService.record(actorId, liveRole, "SOCIAL_CMS_PUBLISH", "social_settings", "1",
                null, Map.of("revision", newRevision), ip);
        AdminState state = requireRow().toAdminState();
        if (sendEmail && state.published() != null) {
            boolean hasAppUpdate = (appUpdateState != null
                    ? appUpdateState.currentAppUpdate()
                    : (appUpdateProperties == null ? null : appUpdateProperties.toPublicInfo())) != null;
            AnnouncementEmailCategory category = AnnouncementEmailCategory.resolve(
                    emailCategory,
                    state.published().titleVi(),
                    state.published().titleEn(),
                    hasAppUpdate);
            eventPublisher.publishEvent(new AnnouncementPublishedEvent(
                    state.revision(), category, state.published(), state.publishedAt()));
        }
        return state;
    }

    /** Takes the live announcement down. Always succeeds when the revision matches — takedown must never be blocked. */
    @Transactional
    public AdminState unpublish(long expectedRevision, UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        int updated = jdbcTemplate.update("""
                UPDATE social_settings
                SET published_title_vi = NULL, published_body_vi = NULL,
                    published_title_en = NULL, published_body_en = NULL, published_at = NULL,
                    revision = revision + 1, updated_at = now()
                WHERE id = 1 AND revision = ?
                """, expectedRevision);
        requireUpdated(updated);
        long newRevision = expectedRevision + 1;
        auditService.record(actorId, liveRole, "SOCIAL_CMS_UNPUBLISH", "social_settings", "1",
                null, Map.of("revision", newRevision), ip);
        return requireRow().toAdminState();
    }

    private void requireUpdated(int updated) {
        if (updated != 1) {
            throw conflict();
        }
    }

    private static ApiException conflict() {
        return ApiException.of(ApiErrorCode.SOCIAL_SETTINGS_CONFLICT,
                "Settings changed since they were loaded; reload and retry");
    }

    private static Announcement validated(String titleVi, String bodyVi, String titleEn, String bodyEn) {
        return new Announcement(
                validatedText(titleVi, MAX_TITLE_LENGTH, "titleVi"),
                validatedText(bodyVi, MAX_BODY_LENGTH, "bodyVi"),
                validatedText(titleEn, MAX_TITLE_LENGTH, "titleEn"),
                validatedText(bodyEn, MAX_BODY_LENGTH, "bodyEn"));
    }

    private static String validatedText(String value, int maxLength, String field) {
        if (value == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, field + " is required");
        }
        String stripped = value.strip();
        if (stripped.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must not contain NUL bytes");
        }
        if (stripped.isEmpty() || stripped.length() > maxLength) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must be 1-" + maxLength + " characters");
        }
        return stripped;
    }

    private SettingsRow requireRow() {
        return jdbcTemplate.queryForObject("""
                SELECT revision, web_enabled, video_uploads_enabled, short_videos_visible,
                       draft_title_vi, draft_body_vi, draft_title_en, draft_body_en,
                       published_title_vi, published_body_vi, published_title_en, published_body_en,
                       published_at
                FROM social_settings WHERE id = 1
                """, (rs, rowNum) -> mapRow(rs));
    }

    private static SettingsRow mapRow(ResultSet rs) throws SQLException {
        return new SettingsRow(
                rs.getLong("revision"),
                rs.getBoolean("web_enabled"),
                rs.getBoolean("video_uploads_enabled"),
                rs.getBoolean("short_videos_visible"),
                announcementOrNull(rs, "draft"),
                announcementOrNull(rs, "published"),
                rs.getTimestamp("published_at") == null ? null
                        : rs.getTimestamp("published_at").toInstant());
    }

    private static Announcement announcementOrNull(ResultSet rs, String prefix) throws SQLException {
        String titleVi = rs.getString(prefix + "_title_vi");
        if (titleVi == null) {
            return null;
        }
        return new Announcement(titleVi, rs.getString(prefix + "_body_vi"),
                rs.getString(prefix + "_title_en"), rs.getString(prefix + "_body_en"));
    }

    private record SettingsRow(long revision, boolean webEnabled, boolean videoUploadsEnabled, boolean shortVideosVisible,
                               Announcement draft, Announcement published, Instant publishedAt) {
        private AdminState toAdminState() {
            return new AdminState(revision, webEnabled, videoUploadsEnabled, shortVideosVisible, draft, published, publishedAt);
        }
    }
}
