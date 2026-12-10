package com.nexachat.retention;

import com.nexachat.attachment.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** B4-T5: Dry-run mode counts candidate orphans without deleting DB rows or S3 objects. */
class RetentionDryRunTest {

    @Test
    void retentionFeedCleanerDryRunCountsCandidatesWithoutDeletions() {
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
}
