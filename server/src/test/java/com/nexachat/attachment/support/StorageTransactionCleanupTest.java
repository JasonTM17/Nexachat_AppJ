package com.nexachat.attachment.support;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.nexachat.attachment.service.StorageService;
public class StorageTransactionCleanupTest {
    private final StorageService storage = mock(StorageService.class);
    private final DataSource source = mock(DataSource.class, RETURNS_DEEP_STUBS);
    private final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    private static final String KEY = "attachments/new.png";

    @Test
    public void transactionStartFailureCompensatesAndKeepsOriginalError() throws Exception {
        when(source.getConnection()).thenThrow(new SQLException("db unavailable"));
        assertThatThrownBy(() -> StorageTransactionCleanup.bind(storage, KEY, transaction, () -> "unused"))
                .isInstanceOf(CannotCreateTransactionException.class).hasRootCauseMessage("db unavailable");
        verify(storage).deleteIfExists(KEY);
    }

    @Test
    public void callerRollbackDeletesObjectBoundInsideIt() {
        TransactionTemplate caller = new TransactionTemplate(transaction.getTransactionManager());
        assertThatThrownBy(() -> caller.execute(status -> {
            StorageTransactionCleanup.bind(storage, KEY, transaction, () -> "bound");
            throw new IllegalStateException("planned rollback");
        })).isInstanceOf(IllegalStateException.class).hasMessage("planned rollback");
        verify(storage).deleteIfExists(KEY);
    }

    @Test
    public void rollbackOnlyDoesNotReturnSuccess() {
        assertThatThrownBy(() -> StorageTransactionCleanup.bind(storage, KEY, transaction, () -> {
            new TransactionTemplate(transaction.getTransactionManager()).executeWithoutResult(status -> status.setRollbackOnly());
            return "not committed";
        })).isInstanceOf(UnexpectedRollbackException.class);
        verify(storage).deleteIfExists(KEY);
    }

    @Test
    public void unknownCommitOutcomeRetainsObjectForReconciliation() throws Exception {
        Connection connection = source.getConnection();
        doThrow(new SQLException("commit failed")).when(connection).commit();
        assertThatThrownBy(() -> StorageTransactionCleanup.bind(storage, KEY, transaction, () -> "bound"))
                .hasRootCauseMessage("commit failed");
        // A commit exception can have an unknown outcome: keep the object rather
        // than deleting a potentially committed reference.
        verify(storage, never()).deleteIfExists(KEY);
    }

    @Test
    public void afterCommitFailureNeverDeletesCommittedObject() {
        IllegalStateException original = new IllegalStateException("listener failed");
        assertThat(catchThrowable(() -> StorageTransactionCleanup.bind(storage, KEY, transaction, () -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw original; }
            });
            return "committed";
        }))).isSameAs(original);
        verify(storage, never()).deleteIfExists(KEY);
    }

    @Test
    public void bindIfUnreferencedSkipsDeleteWhenKeyIsAlreadyReferenced() {
        assertThatThrownBy(() -> StorageTransactionCleanup.bindIfUnreferenced(
                storage, KEY, transaction, () -> true, () -> {
                    throw new IllegalStateException("concurrent unique collision");
                })).isInstanceOf(IllegalStateException.class);
        verify(storage, never()).deleteIfExists(KEY);
    }

    @Test
    public void bindIfUnreferencedDeletesWhenKeyIsStillUnreferenced() {
        assertThatThrownBy(() -> StorageTransactionCleanup.bindIfUnreferenced(
                storage, KEY, transaction, () -> false, () -> {
                    throw new IllegalStateException("quota exceeded");
                })).isInstanceOf(IllegalStateException.class);
        verify(storage).deleteIfExists(KEY);
    }

    @Test
    public void failedReferenceLockRetainsSharedKeyAndOriginalFailure() {
        var original = new IllegalStateException("copy failed");
        assertThat(catchThrowable(() -> StorageTransactionCleanup.bindIfUnreferenced(
                storage, KEY, transaction, () -> { throw new IllegalStateException("lock failed"); },
                () -> { throw original; }))).isSameAs(original);
        verify(storage, never()).deleteIfExists(KEY);
    }

    @Test
    public void joinedFailureDefersCompensationUntilCallerRollsBack() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            assertThatThrownBy(() -> StorageTransactionCleanup.bindIfUnreferenced(
                    storage, KEY, transaction, () -> false,
                    () -> { throw new IllegalStateException("copy failed"); }))
                    .hasMessage("copy failed");
            verifyNoInteractions(storage);
        })).isInstanceOf(UnexpectedRollbackException.class);
        verify(storage).deleteIfExists(KEY);
    }

    @Test
    public void cleanupErrorDoesNotReplaceOriginalBindError() {
        AssertionError original = new AssertionError("bind failed");
        doThrow(new AssertionError("cleanup failed")).when(storage).deleteIfExists(KEY);
        assertThat(catchThrowable(() -> StorageTransactionCleanup.bind(storage, KEY, transaction, () -> {
            throw original;
        }))).isSameAs(original);
        verify(storage).deleteIfExists(KEY);
    }
}
