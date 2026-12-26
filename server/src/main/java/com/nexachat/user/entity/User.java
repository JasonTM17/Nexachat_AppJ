package com.nexachat.user.entity;


import com.nexachat.user.support.DeletedAccountPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * Maps {@code users} (V1__init.sql). {@code phone} is the unique identity in
 * E.164 form (+84912345678); {@code password_hash} holds a bcrypt digest at the
 * configured cost (10; legacy cost-12 digests are re-encoded on next login).
 *
 * <p>Never returned to clients — controllers must map to
 * {@link com.nexachat.user.dto.UserResponse} (NFR-5).
 */
@Entity
@Table(name = "users")
@DynamicUpdate
public class User {

    /** App-side UUID; the DB {@code DEFAULT gen_random_uuid()} stays as a safety net. */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "phone", length = 16)
    private String phone;

    /** bcrypt output is always exactly 60 chars; the column is CHAR(60) not VARCHAR. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "password_hash", length = 60)
    private String passwordHash;

    @Column(name = "display_name", nullable = false, length = 60)
    private String displayName;

    /**
     * Short public profile text (V57), shown on profiles and author sheets.
     * {@code null} = unset; blank is normalized away by the service layer.
     */
    @Column(name = "bio", length = 280)
    private String bio;

    @Column(name = "avatar_url")
    private String avatarUrl;

    @Column(name = "cover_url")
    private String coverUrl;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "show_presence", nullable = false)
    private boolean showPresence = true;

    /**
     * Read-receipt privacy switch (V16). {@code true} (the default) broadcasts
     * this user's {@code MESSAGE_READ} receipts and lets the user receive
     * other members' receipts; {@code false} is the reciprocal Zalo-style
     * "hidden seen" state. Unread counts are never affected.
     */
    @Column(name = "show_seen", nullable = false)
    private boolean showSeen = true;

    @Column(name = "ai_summary_consent", nullable = false)
    private boolean aiSummaryConsent;

    @Column(name = "ai_summary_consent_epoch", nullable = false)
    private long aiSummaryConsentEpoch;

    /**
     * Member-wide default target language for message translation (V37).
     * {@code null} leaves the default to the client's app language; a
     * conversation-level preference overrides it.
     */
    @Column(name = "translate_target_lang", length = 8)
    private String translateTargetLang;

    @Column(name = "social_notifications_enabled", nullable = false)
    private boolean socialNotificationsEnabled;

    /**
     * Opt-in switch for non-essential email notifications (V106): app release
     * broadcasts, admin announcements, and welcome emails. Defaults to {@code false};
     * user-initiated security/OTP emails are unaffected.
     */
    @Column(name = "email_notifications_enabled", nullable = false)
    private boolean emailNotificationsEnabled;

    /** Scheduled quiet hours for non-call push notifications (V107). */
    @Column(name = "quiet_hours_enabled", nullable = false)
    private boolean quietHoursEnabled;

    @Column(name = "quiet_hours_start_minute", nullable = false)
    private short quietHoursStartMinute = 1380;

    @Column(name = "quiet_hours_end_minute", nullable = false)
    private short quietHoursEndMinute = 420;

    @Column(name = "quiet_hours_timezone", nullable = false, length = 64)
    private String quietHoursTimezone = "UTC";

    /** Quick mute expiration for non-call push notifications (V107). */
    @Column(name = "push_muted_until")
    private Instant pushMutedUntil;

    /** Preferred UI/email language code (vi, en, ja, ko, zh, es) synced from clients (V107). */
    @Column(name = "preferred_language", length = 16)
    private String preferredLanguage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * Access tokens issued at or before this instant are rejected. {@code null} means
     * no cutoff. Stamped by logout, logout-all and password change.
     */
    @Column(name = "tokens_valid_after")
    private Instant tokensValidAfter;

    /** Incremented under the user row lock at each access-token revocation. */
    @Column(name = "access_token_version", nullable = false)
    private long accessTokenVersion;

    /** Non-null once the owner has deleted the account through DELETE /users/me. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /**
     * Global account role (V36, extended in V90). {@code USER} is the default
     * and carries no extra privileges. {@code ADMIN} has full console access,
     * {@code MODERATOR} keeps the existing staff moderation capabilities,
     * {@code AUDITOR} is read-only across the console and {@code SUPPORT} is
     * read-only plus alert notes and force-logout of plain user accounts.
     * Stored per account — never read from the JWT, so a demotion or
     * suspension takes effect on the next request.
     */
    public enum Role {
        USER,
        MODERATOR,
        ADMIN,
        AUDITOR,
        SUPPORT
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 16)
    private Role role = Role.USER;

    /**
     * Account classification (V100). HUMAN rows may own bots and use human
     * credentials; BOT rows are credential-free senders outside every human
     * roster/contact/block relationship. Immutable after insert.
     */
    public enum AccountKind {
        HUMAN,
        BOT
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "account_kind", nullable = false, length = 8, updatable = false)
    private AccountKind accountKind = AccountKind.HUMAN;

    /** Non-null while an administrator has suspended the account (V36). */
    @Column(name = "suspended_at")
    private Instant suspendedAt;

    @Column(name = "suspended_reason")
    private String suspendedReason;

    @Column(name = "suspended_by")
    private UUID suspendedBy;

    @Column(name = "email", length = 254)
    private String email;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    protected User() {
        // JPA only
    }

    public static User create(String phone, String passwordHash, String displayName) {
        User user = new User();
        user.phone = phone;
        user.passwordHash = passwordHash;
        user.displayName = displayName;
        return user;
    }

    /**
     * Bot identity factory (V100): suspended, credential-free, presence/seen
     * off, role USER. Callers insert the matching {@code bots} registry row.
     */
    public static User createBot(String displayName) {
        User user = new User();
        user.accountKind = AccountKind.BOT;
        user.displayName = displayName;
        user.showPresence = false;
        user.showSeen = false;
        user.suspend(Instant.now(), "Bot identity", null);
        return user;
    }

    /** Google sign-up path: no phone, no password; verified email from the ID token. */
    public static User createGoogleOnly(String displayName, String normalizedEmail, Instant emailVerifiedAt) {
        User user = new User();
        user.displayName = displayName;
        user.email = normalizedEmail;
        user.emailVerifiedAt = emailVerifiedAt;
        return user;
    }

    /** Email sign-up path: no phone; the address was verified with a mailed code. */
    public static User createEmailAccount(String displayName, String normalizedEmail,
                                          String passwordHash, Instant emailVerifiedAt) {
        User user = new User();
        user.displayName = displayName;
        user.passwordHash = passwordHash;
        user.email = normalizedEmail;
        user.emailVerifiedAt = emailVerifiedAt;
        return user;
    }

    @PrePersist
    public void onPrePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public String getPhone() {
        return phone;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getBio() {
        return bio;
    }

    public void changeBio(String bio) {
        this.bio = bio == null || bio.isBlank() ? null : bio.trim();
    }

    public String getCoverUrl() { return coverUrl; }

    public void changeCoverUrl(String coverUrl) { this.coverUrl = coverUrl; }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getTokensValidAfter() {
        return tokensValidAfter;
    }

    public long getAccessTokenVersion() {
        return accessTokenVersion;
    }

    /**
     * Rejects every access token issued at or before {@code cutoff}. Called by
     * logout, logout-all and password change.
     */
    public void invalidateAccessTokens(Instant cutoff) {
        accessTokenVersion = Math.incrementExact(accessTokenVersion);
        if (tokensValidAfter == null || cutoff.isAfter(tokensValidAfter)) {
            tokensValidAfter = cutoff;
        }
    }

    public boolean isShowPresence() {
        return showPresence;
    }

    public boolean isShowSeen() {
        return showSeen;
    }

    public boolean isAiSummaryConsent() {
        return aiSummaryConsent;
    }

    public String getTranslateTargetLang() {
        return translateTargetLang;
    }

    public long getAiSummaryConsentEpoch() {
        return aiSummaryConsentEpoch;
    }

    public boolean isSocialNotificationsEnabled() {
        return socialNotificationsEnabled;
    }

    public void changeSocialNotificationsEnabled(boolean enabled) {
        this.socialNotificationsEnabled = enabled;
    }

    public boolean isEmailNotificationsEnabled() {
        return emailNotificationsEnabled;
    }

    public void changeEmailNotificationsEnabled(boolean enabled) {
        this.emailNotificationsEnabled = enabled;
    }

    public boolean isQuietHoursEnabled() {
        return quietHoursEnabled;
    }

    public void changeQuietHoursEnabled(boolean enabled) {
        this.quietHoursEnabled = enabled;
    }

    public int getQuietHoursStartMinute() {
        return quietHoursStartMinute;
    }

    public void changeQuietHoursStartMinute(int minute) {
        this.quietHoursStartMinute = (short) minute;
    }

    public int getQuietHoursEndMinute() {
        return quietHoursEndMinute;
    }

    public void changeQuietHoursEndMinute(int minute) {
        this.quietHoursEndMinute = (short) minute;
    }

    public String getQuietHoursTimezone() {
        return quietHoursTimezone;
    }

    public void changeQuietHoursTimezone(String timezone) {
        this.quietHoursTimezone = timezone;
    }

    public Instant getPushMutedUntil() {
        return pushMutedUntil;
    }

    public void changePushMutedUntil(Instant pushMutedUntil) {
        this.pushMutedUntil = pushMutedUntil;
    }

    public String getPreferredLanguage() {
        return preferredLanguage;
    }

    public void changePreferredLanguage(String preferredLanguage) {
        this.preferredLanguage = preferredLanguage;
    }

    public void changeDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public void changeAvatarUrl(String avatarUrl) {
        this.avatarUrl = avatarUrl;
    }

    public void changePasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public void changeShowPresence(boolean showPresence) {
        this.showPresence = showPresence;
    }

    public void changeShowSeen(boolean showSeen) {
        this.showSeen = showSeen;
    }

    public void changeAiSummaryConsent(boolean aiSummaryConsent) {
        if (this.aiSummaryConsent != aiSummaryConsent) {
            aiSummaryConsentEpoch++;
        }
        this.aiSummaryConsent = aiSummaryConsent;
    }

    public void changeTranslateTargetLang(String translateTargetLang) {
        this.translateTargetLang = translateTargetLang;
    }

    public void recordLastSeen(Instant lastSeenAt) {
        this.lastSeenAt = lastSeenAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public String getEmail() {
        return email;
    }

    public Instant getEmailVerifiedAt() {
        return emailVerifiedAt;
    }

    public boolean hasVerifiedEmail() {
        return email != null && emailVerifiedAt != null;
    }

    /** True when this row has a password hash, including the deletion tombstone. */
    public boolean hasPassword() {
        return passwordHash != null && !passwordHash.isBlank();
    }

    public void changePhone(String phone) {
        this.phone = phone;
    }

    public void removePhone() {
        this.phone = null;
    }

    public void changeEmail(String email) {
        this.email = email;
        this.emailVerifiedAt = null;
    }

    public void verifyEmail(Instant verifiedAt) {
        this.emailVerifiedAt = verifiedAt;
    }

    public void removeEmail() {
        this.email = null;
        this.emailVerifiedAt = null;
    }

    public Role getRole() {
        return role;
    }

    public AccountKind getAccountKind() {
        return accountKind;
    }

    public boolean isBot() {
        return accountKind == AccountKind.BOT;
    }

    public void changeRole(Role role) {
        this.role = role;
    }

    public Instant getSuspendedAt() {
        return suspendedAt;
    }

    public String getSuspendedReason() {
        return suspendedReason;
    }

    public UUID getSuspendedBy() {
        return suspendedBy;
    }

    public boolean isSuspended() {
        return suspendedAt != null;
    }

    /**
     * Marks the account suspended (V36). Callers are responsible for revoking
     * refresh and access tokens; this only records the flag the auth filters
     * then enforce.
     */
    public void suspend(Instant at, String reason, UUID actorId) {
        this.suspendedAt = at;
        this.suspendedReason = reason;
        this.suspendedBy = actorId;
    }

    public void unsuspend() {
        this.suspendedAt = null;
        this.suspendedReason = null;
        this.suspendedBy = null;
    }

    /**
     * Marks the account deleted: frees {@link #phone}, scrubs profile fields and
     * stamps {@link #deletedAt}. Called only from account deletion.
     */
    public void markDeleted(Instant deletedAt) {
        this.deletedAt = deletedAt;
        this.phone = null;
        this.displayName = DeletedAccountPolicy.DISPLAY_NAME;
        this.bio = null;
        this.avatarUrl = null;
        this.coverUrl = null;
        this.showPresence = false;
        this.showSeen = false;
        aiSummaryConsent = false;
        aiSummaryConsentEpoch++;
        this.lastSeenAt = null;
        this.email = null;
        this.emailVerifiedAt = null;
        this.passwordHash = DeletedAccountPolicy.TOMBSTONE_PASSWORD_HASH;
    }
}
