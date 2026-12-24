package com.nexachat.user;

import com.nexachat.rag.support.VectorCache;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;
import com.nexachat.user.repository.AccountDeletionJdbcSupport;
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
