package com.nexachat.user.repository;


import com.nexachat.user.entity.User;
import com.nexachat.user.model.UserAuthValidity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

public interface UserRepository extends JpaRepository<User, UUID> {

    /** Active HUMAN account with this phone, for login/register/search. */
    default Optional<User> findByPhoneAndDeletedAtIsNull(String phone) {
        return findActiveByPhoneAndAccountKind(phone, User.AccountKind.HUMAN);
    }

    @Query("SELECT u FROM User u WHERE u.phone = :phone AND u.deletedAt IS NULL"
            + " AND u.accountKind = :kind")
    Optional<User> findActiveByPhoneAndAccountKind(@Param("phone") String phone,
                                                   @Param("kind") User.AccountKind kind);

    /** Active HUMAN user with a verified recovery email, for exact email search and add-by-email. */
    default Optional<User> findActiveByVerifiedEmail(String email) {
        return findActiveByVerifiedEmailAndAccountKind(email, User.AccountKind.HUMAN);
    }

    /** Active account by id, for add-by-userId and profile resolution. */
    Optional<User> findByIdAndDeletedAtIsNull(UUID id);

    /** Active user with a verified recovery email, for exact email search and add-by-email. */
    @Query("""
            SELECT u FROM User u
            WHERE u.email = :email
              AND u.emailVerifiedAt IS NOT NULL
              AND u.deletedAt IS NULL
              AND u.accountKind = :kind
            """)
    Optional<User> findActiveByVerifiedEmailAndAccountKind(@Param("email") String email,
                                                           @Param("kind") User.AccountKind kind);

    /** Active, non-suspended, opted-in accounts with verified email addresses for broadcast notices. */
    @Query("""
            SELECT new com.nexachat.mail.model.EmailRecipient(u.id, u.email, u.displayName, u.preferredLanguage)
            FROM User u
            WHERE u.deletedAt IS NULL
              AND u.suspendedAt IS NULL
              AND u.email IS NOT NULL
              AND u.emailVerifiedAt IS NOT NULL
              AND u.emailNotificationsEnabled = true
            ORDER BY u.id
            """)
    List<com.nexachat.mail.model.EmailRecipient> findActiveVerifiedEmailRecipients();

    /** Disables non-essential email notifications for RFC 8058 one-click unsubscribe. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE User u SET u.emailNotificationsEnabled = false WHERE u.id = :id AND u.deletedAt IS NULL")
    int disableEmailNotificationsById(@Param("id") UUID id);

    /** Batch-reads push silence settings (quiet hours & quick mute) for notification fan-out. */
    @Query("""
            SELECT new com.nexachat.notification.model.PushSilenceConfig(
                u.id, u.quietHoursEnabled, CAST(u.quietHoursStartMinute AS integer),
                CAST(u.quietHoursEndMinute AS integer), u.quietHoursTimezone, u.pushMutedUntil)
            FROM User u
            WHERE u.id IN :ids AND u.deletedAt IS NULL
            """)
    List<com.nexachat.notification.model.PushSilenceConfig> findPushSilenceConfigsByIdIn(
            @Param("ids") java.util.Collection<UUID> ids);

    /** Count of active, non-suspended, opted-in accounts eligible for broadcast emails. */
    @Query("""
            SELECT COUNT(u)
            FROM User u
            WHERE u.deletedAt IS NULL
              AND u.suspendedAt IS NULL
              AND u.email IS NOT NULL
              AND u.emailVerifiedAt IS NOT NULL
              AND u.emailNotificationsEnabled = true
            """)
    long countActiveVerifiedEmailRecipients();

    default boolean existsByPhoneAndDeletedAtIsNull(String phone) {
        return existsActiveByPhoneAndAccountKind(phone, User.AccountKind.HUMAN);
    }

    @Query("SELECT CASE WHEN COUNT(u) > 0 THEN true ELSE false END FROM User u"
            + " WHERE u.phone = :phone AND u.deletedAt IS NULL AND u.accountKind = :kind")
    boolean existsActiveByPhoneAndAccountKind(@Param("phone") String phone,
                                              @Param("kind") User.AccountKind kind);

    default boolean existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(String email) {
        return existsActiveByEmailAndAccountKind(email, User.AccountKind.HUMAN);
    }

    @Query("SELECT CASE WHEN COUNT(u) > 0 THEN true ELSE false END FROM User u"
            + " WHERE u.email = :email AND u.emailVerifiedAt IS NOT NULL"
            + " AND u.deletedAt IS NULL AND u.accountKind = :kind")
    boolean existsActiveByEmailAndAccountKind(@Param("email") String email,
                                              @Param("kind") User.AccountKind kind);

    default boolean existsVerifiedEmailForOtherUser(String email, UUID userId) {
        return existsVerifiedEmailForOtherUserAndAccountKind(email, userId, User.AccountKind.HUMAN);
    }

    @Query("SELECT CASE WHEN COUNT(u) > 0 THEN true ELSE false END FROM User u"
            + " WHERE u.email = :email AND u.emailVerifiedAt IS NOT NULL"
            + " AND u.deletedAt IS NULL AND u.id <> :userId AND u.accountKind = :kind")
    boolean existsVerifiedEmailForOtherUserAndAccountKind(@Param("email") String email,
                                                          @Param("userId") UUID userId,
                                                          @Param("kind") User.AccountKind kind);

    /**
     * Access-token cutoff, role and suspension flag for the JWT filter's hot
     * path, plus proof that the account still exists. A projection, not the
     * entity: the filter only needs these values and must not load (or lock)
     * the whole user row.
     */
    @Query("SELECT new com.nexachat.user.model.UserAuthValidity(u.id, u.tokensValidAfter, u.role,"
            + " u.suspendedAt IS NOT NULL, u.accessTokenVersion)"
            + " FROM User u WHERE u.id = :id AND u.deletedAt IS NULL")
    Optional<UserAuthValidity> findAuthValidityById(@Param("id") UUID id);

    /** HUMAN-only admission projection; BOT rows never qualify for human JWT/STOMP. */
    default Optional<UserAuthValidity> findHumanAuthValidityById(UUID id) {
        return findAuthValidityByIdAndAccountKind(id, User.AccountKind.HUMAN);
    }

    @Query("SELECT new com.nexachat.user.model.UserAuthValidity(u.id, u.tokensValidAfter, u.role,"
            + " u.suspendedAt IS NOT NULL)"
            + " FROM User u WHERE u.id = :id AND u.deletedAt IS NULL AND u.accountKind = :kind")
    Optional<UserAuthValidity> findAuthValidityByIdAndAccountKind(@Param("id") UUID id,
                                                                  @Param("kind") User.AccountKind kind);

    /** Current account classification for bounded owner/relationship guards. */
    @Query("SELECT u.accountKind FROM User u WHERE u.id = :id")
    Optional<User.AccountKind> findAccountKindById(@Param("id") UUID id);

    /** Non-locking active HUMAN lookup for owner/relationship checks. */
    default Optional<User> findActiveHumanById(UUID id) {
        return findActiveByIdAndAccountKind(id, User.AccountKind.HUMAN);
    }

    @Query("SELECT u FROM User u WHERE u.id = :id AND u.deletedAt IS NULL AND u.accountKind = :kind")
    Optional<User> findActiveByIdAndAccountKind(@Param("id") UUID id,
                                                @Param("kind") User.AccountKind kind);

    /**
     * Non-locking role read. Callers that lock rows in a fixed order use it
     * to size the lock set first; the authoritative role is always re-read
     * under the row lock afterwards.
     */
    @Query("SELECT u.role FROM User u WHERE u.id = :id")
    Optional<User.Role> findRoleById(@Param("id") UUID id);

    /** Accounts holding the ADMIN role — guards the last-admin invariant. */
    long countByRoleAndDeletedAtIsNull(User.Role role);

    /**
     * The read-receipt privacy flag for the outbound receipt filter and the
     * AFTER_COMMIT broadcast gate. A projection, not the entity: neither path
     * needs the whole row, and the outbound path runs per recipient session.
     */
    @Query("SELECT u.showSeen FROM User u WHERE u.id = :id")
    Optional<Boolean> findShowSeenById(@Param("id") UUID id);

    @Query("SELECT u.id, u.showSeen FROM User u WHERE u.id IN :ids")
    List<Object[]> findShowSeenByIdIn(@Param("ids") java.util.Collection<UUID> ids);

    /**
     * {@code SELECT ... FOR UPDATE} on the user row — serializes the
     * per-user conversation pin ceiling so concurrent NEW pins cannot both
     * consume the same remaining slot.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Best-effort login rehash: swaps the stored password hash only while the row
     * still holds the exact hash that was verified and the account is active.
     * A concurrent password change, password reset, account deletion or
     * suspension makes this a no-op (0 rows), so an upgrade can never overwrite a
     * newer credential. Callers run this in a short transaction outside the
     * main sign-in transaction so a failure cannot block a valid login.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE User u
            SET u.passwordHash = :upgradedHash
            WHERE u.id = :userId
              AND u.passwordHash = :expectedHash
              AND u.deletedAt IS NULL
              AND u.suspendedAt IS NULL
            """)
    int upgradePasswordHashIfUnchanged(@Param("userId") UUID userId,
                                       @Param("expectedHash") String expectedHash,
                                       @Param("upgradedHash") String upgradedHash);

    /** Bounded UUID keyset page used by opt-in Firebase projection backfill. */
    @Query("SELECT u.id FROM User u WHERE (:afterId IS NULL OR u.id > :afterId) ORDER BY u.id")
    List<UUID> findIdsAfter(@Param("afterId") UUID afterId, Pageable pageable);

    /**
     * Locks the given user rows {@code FOR KEY SHARE} in UUID order. This is the
     * same lock mode the FK checks of a message, call record, poll, reminder or
     * pin insert take on their user parents, taken explicitly and sorted so a
     * caller can establish the canonical user -&gt; conversation -&gt; message
     * order before it takes a conversation or message row lock.
     */
    @Query(value = """
            SELECT u.id FROM users u
            WHERE u.id IN (:ids)
            ORDER BY u.id
            FOR KEY SHARE
            """, nativeQuery = true)
    List<UUID> lockForKeyShareSorted(@Param("ids") List<UUID> ids);

    /**
     * Locks the given user rows {@code FOR SHARE} in UUID order. Readers use
     * this mode so sorted FOR NO KEY UPDATE block/unblock writers conflict
     * with publication/admission checks; parent rows are always locked before
     * any cross-table kind/relationship validation.
     */
    @Query(value = """
            SELECT u.id FROM users u
            WHERE u.id IN (:ids)
            ORDER BY u.id
            FOR SHARE
            """, nativeQuery = true)
    List<UUID> lockForShareSorted(@Param("ids") List<UUID> ids);

    /** Locks the given user rows {@code FOR NO KEY UPDATE} in UUID order. */
    @Query(value = """
            SELECT u.id FROM users u
            WHERE u.id IN (:ids)
            ORDER BY u.id
            FOR NO KEY UPDATE
            """, nativeQuery = true)
    List<UUID> lockForNoKeyUpdateSorted(@Param("ids") List<UUID> ids);

    /**
     * Locks a set of active HUMAN user rows in a stable order before creating
     * relationships that refer to them. Callers must pass a non-empty id list.
     */
    default List<User> findActiveUsersByIdsForUpdate(List<UUID> ids) {
        return findActiveUsersByIdsAndAccountKindForUpdate(ids, User.AccountKind.HUMAN);
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id IN :ids AND u.deletedAt IS NULL"
            + " AND u.accountKind = :kind ORDER BY u.id")
    List<User> findActiveUsersByIdsAndAccountKindForUpdate(@Param("ids") List<UUID> ids,
                                                           @Param("kind") User.AccountKind kind);

    /**
     * Case-insensitive {@code displayName} prefix search for GET /users/search?q=.
     * Only active HUMAN accounts are returned; BOT senders are never searchable
     * as people. The caller is always excluded. {@code prefix} must arrive
     * LIKE-escaped ({@code \\}, {@code %}, {@code _}) — see
     * {@link UserService#search} — so a literal {@code %} in the query cannot
     * widen into a wildcard scan. Case folding via {@code LOWER()} keeps this
     * portable JPQL (no vendor ILIKE). The row cap comes from the
     * {@link Pageable}, keeping LIMIT out of the JPQL.
     */
    default List<User> searchByDisplayNamePrefix(String prefix, UUID excludeId, Pageable pageable) {
        return searchByDisplayNamePrefixAndAccountKind(prefix, excludeId, User.AccountKind.HUMAN, pageable);
    }

    @Query("""
            SELECT u FROM User u
            WHERE u.id <> :excludeId
              AND u.deletedAt IS NULL
              AND u.accountKind = :kind
              AND LOWER(u.displayName) LIKE LOWER(:prefix) || '%' ESCAPE '\\'
            ORDER BY u.displayName
            """)
    List<User> searchByDisplayNamePrefixAndAccountKind(@Param("prefix") String prefix,
                                                       @Param("excludeId") UUID excludeId,
                                                       @Param("kind") User.AccountKind kind,
                                                       Pageable pageable);
}
