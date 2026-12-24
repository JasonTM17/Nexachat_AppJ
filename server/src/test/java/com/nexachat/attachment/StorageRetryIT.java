package com.nexachat.attachment;

import com.nexachat.testutil.PostgresTestDatabase;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.StorageContentPolicy;
import com.nexachat.attachment.support.StorageTransactionCleanup;
public class StorageRetryIT {
    @ParameterizedTest
    @ValueSource(strings = {"attachments", "feed"})
    public void retryCannotCommitBetweenReferenceCheckAndDeletion(String scope) throws Exception {
        try (var db = PostgresTestDatabase.create("storage-retry")) {
            var source = db.dataSource();
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE owners (id int PRIMARY KEY)");
            jdbc.execute("INSERT INTO owners VALUES (1)");
            jdbc.execute("CREATE TABLE refs (storage_key text PRIMARY KEY)");
            String key = StorageContentPolicy.newStorageKey(scope, "image/png");
            boolean feed = scope.equals("feed");
            Runnable lock = () -> jdbc.execute(feed ? "SELECT pg_advisory_xact_lock(1)"
                    : "SELECT id FROM owners WHERE id = 1 FOR UPDATE");
            var cleanupTransaction = new AtomicReference<Boolean>();
            var file = new AtomicReference<String>();
            var checked = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var storage = mock(StorageService.class);
            doAnswer(call -> {
                cleanupTransaction.set(TransactionSynchronizationManager.isSynchronizationActive());
                checked.countDown();
                if (!resume.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("cleanup timeout");
                file.set(null);
                return null;
            }).when(storage).deleteIfExists(key);
            var first = CompletableFuture.runAsync(() -> assertThatThrownBy(() ->
                    StorageTransactionCleanup.bindIfUnreferenced(storage, key, tx, () -> {
                        lock.run();
                        return jdbc.queryForObject("SELECT EXISTS(SELECT FROM refs WHERE storage_key = ?)",
                                Boolean.class, key);
                    }, () -> {
                        lock.run();
                        file.set("first");
                        throw new IllegalStateException("rollback");
                    })).hasMessage("rollback"));
            Runnable retry = () -> {
                file.set("retry");
                jdbc.update("INSERT INTO refs VALUES (?)", key);
            };
            boolean entered;
            try {
                assertThat(checked.await(15, TimeUnit.SECONDS)).isTrue();
                entered = tx.execute(status -> {
                    boolean acquired = jdbc.queryForObject(feed ? "SELECT pg_try_advisory_xact_lock(1)"
                            : "SELECT EXISTS(SELECT id FROM owners WHERE id = 1 FOR UPDATE SKIP LOCKED)", Boolean.class);
                    if (acquired) retry.run();
                    return acquired;
                });
            } finally {
                resume.countDown();
                first.get(15, TimeUnit.SECONDS);
            }
            if (!entered) tx.executeWithoutResult(status -> {
                lock.run();
                retry.run();
            });
            assertThat(jdbc.queryForObject("SELECT storage_key FROM refs", String.class)).isEqualTo(key);
            assertThat(file.get()).isEqualTo("retry");
            assertThat(entered).isFalse();
            assertThat(cleanupTransaction.get()).as("fresh Spring transaction through deletion").isTrue();
        }
    }
}
