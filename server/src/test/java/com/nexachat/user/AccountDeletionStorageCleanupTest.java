package com.nexachat.user;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.nexachat.user.service.AccountDeletionService;
/** The account transaction has already committed before these deletes run. */
public class AccountDeletionStorageCleanupTest {

    @Test
    public void aFailedDeleteIsReportedButDoesNotEscape() {
        boolean deleted = AccountDeletionService.deleteKeySafely("uploads/a",
                () -> {
                    throw new IllegalStateException("storage unavailable");
                });

        assertThat(deleted).isFalse();
    }

    @Test
    public void theRemainingKeysAreStillAttemptedAfterAFailure() {
        List<String> attempted = new ArrayList<>();

        AccountDeletionService.deleteKeySafely("uploads/a", () -> {
            attempted.add("uploads/a");
            throw new IllegalStateException("storage unavailable");
        });
        AccountDeletionService.deleteKeySafely("uploads/b", () -> attempted.add("uploads/b"));

        assertThat(attempted).containsExactly("uploads/a", "uploads/b");
    }

    @Test
    public void anErrorFromTheStoreIsAlsoContained() {
        boolean deleted = AccountDeletionService.deleteKeySafely("uploads/a",
                () -> {
                    throw new AssertionError("store crashed");
                });

        assertThat(deleted).isFalse();
    }
}
