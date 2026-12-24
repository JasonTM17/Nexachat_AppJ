package com.nexachat.retention;

import com.nexachat.attachment.support.PendingPresignStore;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.ops.support.ScheduledAdvisoryLock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import java.time.OffsetDateTime;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.exception.RetentionFeedCleaner;
import com.nexachat.retention.service.RetentionAttachmentCleaner;
import com.nexachat.retention.service.RetentionJobRunner;
import com.nexachat.retention.service.RetentionPollCleaner;
/** B4-T5: Dry-run mode counts candidate orphans without deleting DB rows or S3 objects. */
public class RetentionDryRunTest {

    @Test
    public void retentionFeedCleanerDryRunCountsCandidatesWithoutDeletions() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StorageService storage = mock(StorageService.class);
        RetentionProperties props = new RetentionProperties();
        props.setEnabled(true);
        props.setDryRun(true);
        props.setBatchSize(50);

        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(3, 2);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(4);

        RetentionFeedCleaner cleaner = new RetentionFeedCleaner(jdbc, storage, props);
        RetentionJobRunner.JobRunResult result = cleaner.run(true);

        assertThat(result.rowsAffected()).isEqualTo(9);
        assertThat(result.filesDeleted()).isZero();
        assertThat(result.errors()).isZero();
        verify(storage, never()).deleteIfExists(anyString());
        verify(jdbc, never()).update(anyString(), (Object[]) any());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void presignedUploadsCleanupQueuesObjectAfterRowDeleteAndReportsStorageFailure() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StorageService storage = mock(StorageService.class);
        PendingPresignStore store = mock(PendingPresignStore.class);
        ObjectProvider<StorageService> storageProvider = mock(ObjectProvider.class);
        ObjectProvider<PendingPresignStore> storeProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        when(storeProvider.getIfAvailable()).thenReturn(store);

        RetentionProperties props = new RetentionProperties();
        props.setEnabled(true);
        props.getJobs().getPresignedUploads().setEnabled(true);

        List<String> keys = List.of("attachments/ok.png", "attachments/fail.png");
        when(store.deleteExpiredReturningStorageKeys(any(OffsetDateTime.class), eq(100)))
                .thenReturn(keys);
        when(store.isStorageKeyReferenced(anyString())).thenReturn(false);
        when(jdbc.query(contains("FROM pending_storage_deletions"), any(RowMapper.class),
                anyString(), anyInt())).thenReturn(keys, List.of());
        doThrow(new RuntimeException("S3 timeout")).when(storage).deleteIfExists("attachments/fail.png");

        PlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
            @Override protected void doCommit(DefaultTransactionStatus status) { }
            @Override protected void doRollback(DefaultTransactionStatus status) { }
        };
        RetentionJobRunner runner = new RetentionJobRunner(
                jdbc, props, new SyncProperties(),
                mock(RetentionAttachmentCleaner.class),
                mock(RetentionPollCleaner.class),
                mock(RetentionFeedCleaner.class),
                new SimpleMeterRegistry(),
                txManager,
                mock(ScheduledAdvisoryLock.class),
                storageProvider,
                storeProvider);

        RetentionJobRunner.JobRunResult result = runner.runNow(
                RetentionJobRunner.Job.PRESIGNED_UPLOADS, false);

        assertThat(result.rowsAffected()).isEqualTo(2);
        assertThat(result.filesDeleted()).isEqualTo(1);
        assertThat(result.errors()).isEqualTo(1);
        var order = inOrder(store, storage);
        order.verify(store).deleteExpiredReturningStorageKeys(any(OffsetDateTime.class), eq(100));
        order.verify(storage).deleteIfExists("attachments/ok.png");
        verify(store, never()).deleteByIds(any());
    }
}
