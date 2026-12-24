package com.nexachat.attachment.service;

import com.nexachat.ops.support.ScheduledAdvisoryLock;
import com.nexachat.ops.support.ScheduledLockIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import com.nexachat.attachment.support.AvatarUrlPolicy;
/** Serializes avatar reference changes and file removal with the orphan sweep. */
@Component
@Profile("!test")
public class AvatarReferenceCoordinator {

    private static final Logger log = LoggerFactory.getLogger(AvatarReferenceCoordinator.class);

    private final JdbcTemplate jdbcTemplate;
    private final ScheduledAdvisoryLock advisoryLock;
    private final StorageService storageService;

    public AvatarReferenceCoordinator(
            JdbcTemplate jdbcTemplate,
            ScheduledAdvisoryLock advisoryLock,
            StorageService storageService) {
        this.jdbcTemplate = jdbcTemplate;
        this.advisoryLock = advisoryLock;
        this.storageService = storageService;
    }

    /** Must be called inside the transaction that changes a user/group avatar reference. */
    public void lockForTransaction() {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
                statement.setLong(1, ScheduledLockIds.AVATAR_ORPHAN_SWEEP);
                statement.execute();
            }
            return null;
        });
    }

    public Set<String> referencedAvatarKeys() {
        return jdbcTemplate.execute((ConnectionCallback<Set<String>>) this::referencedAvatarKeys);
    }

    public Set<String> referencedAvatarKeys(Connection connection) throws SQLException {
        Set<String> keys = new HashSet<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT avatar_url FROM users
                WHERE avatar_url LIKE '%/api/v1/files/%'
                UNION
                SELECT cover_url FROM users
                WHERE cover_url LIKE '%/api/v1/files/%'
                UNION
                SELECT avatar_url FROM conversations
                WHERE avatar_url LIKE '%/api/v1/files/%'
                """);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String key = AvatarUrlPolicy.storageKeyFromUrl(rows.getString(1));
                if (key != null) {
                    keys.add(key);
                }
            }
        }
        return keys;
    }

    /** Deletes a superseded key only when no committed row references it. */
    public void deleteIfUnreferenced(String storageKey) {
        if (storageKey == null) {
            return;
        }
        try {
            advisoryLock.withLock(ScheduledLockIds.AVATAR_ORPHAN_SWEEP, connection -> {
                if (!referencedAvatarKeys(connection).contains(storageKey)) {
                    storageService.deleteIfExists(storageKey);
                }
                return Boolean.TRUE;
            });
        } catch (RuntimeException failure) {
            log.warn("Avatar cleanup deferred ({})", failure.getClass().getSimpleName());
        }
    }

    public void deleteIfUnreferencedAfterCommit(String storageKey) {
        if (storageKey == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteIfUnreferenced(storageKey);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteIfUnreferenced(storageKey);
            }
        });
    }
}
