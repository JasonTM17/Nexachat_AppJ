package com.nexachat.testutil;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Shared PostgreSQL table-reset helper for integration tests.
 *
 * <p>{@code TRUNCATE users CASCADE} acquires {@code AccessExclusiveLock} on every
 * child table, so background maintenance sweeps can contend with it briefly and
 * raise lock timeouts ({@code 55P03}) or deadlocks ({@code 40P01}). Retrying with
 * a bounded {@code lock_timeout} avoids flaky failures from transient contention.
 */
public final class DatabaseResetSupport {

    private static final int LOCK_TIMEOUT_MS = 5000;
    private static final int MAX_ATTEMPTS = 5;

    private DatabaseResetSupport() {
    }

    public static void truncateUsersCascade(JdbcTemplate jdbc) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                jdbc.execute((ConnectionCallback<Void>) connection -> {
                    try (Statement statement = connection.createStatement()) {
                        statement.execute("SET lock_timeout = " + LOCK_TIMEOUT_MS);
                        try {
                            statement.execute("TRUNCATE users CASCADE");
                        } finally {
                            try {
                                statement.execute("SET lock_timeout = 0");
                            } catch (SQLException ignored) {
                                // Ignore reset failure on a closing connection so the original error surfaces.
                            }
                        }
                    }
                    return null;
                });
                return;
            } catch (DataAccessException ex) {
                if (!isRetryableLockFailure(ex) || attempt == MAX_ATTEMPTS) {
                    throw ex;
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100L * attempt));
            }
        }
    }

    private static boolean isRetryableLockFailure(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof SQLException sqlEx) {
                String state = sqlEx.getSQLState();
                if ("55P03".equals(state) || "40P01".equals(state)) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
