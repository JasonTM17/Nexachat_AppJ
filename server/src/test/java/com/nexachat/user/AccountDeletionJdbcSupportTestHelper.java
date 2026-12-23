package com.nexachat.user;

import com.nexachat.rag.VectorCache;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

/** Package bridge so cross-package unit tests can invoke package-private cleanup helpers cleanly. */
public final class AccountDeletionJdbcSupportTestHelper {

    private AccountDeletionJdbcSupportTestHelper() {
    }

    public static void createAndScrub(
            ObjectProvider<JdbcTemplate> jdbcProvider,
            ObjectProvider<VectorCache> cacheProvider,
            UUID userId) {
        new AccountDeletionJdbcSupport(jdbcProvider, cacheProvider).scrubAiData(userId);
    }
}
