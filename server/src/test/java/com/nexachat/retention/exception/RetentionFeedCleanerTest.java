package com.nexachat.retention.exception;

import com.nexachat.attachment.service.StorageService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.service.RetentionJobRunner;
/** Unit regression coverage for carousel image protection and cleanup in {@link RetentionFeedCleaner}. */
public class RetentionFeedCleanerTest {

    @Test
    @SuppressWarnings("unchecked")
    public void purgesCarouselImagesFromPurgedPostAndGuardsSweepAgainstPublicPostImages() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StorageService storage = mock(StorageService.class);
        RetentionProperties props = new RetentionProperties();
        props.setEnabled(true);
        props.setDryRun(false);
        props.setBatchSize(50);

        UUID postId = UUID.randomUUID();
        UUID coverImageId = UUID.randomUUID();
        UUID carouselImageId = UUID.randomUUID();

        // Comment batch deleted count
        when(jdbc.queryForObject(contains("DELETE FROM public_comments"), eq(Integer.class),
                any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(0);

        // Select dead posts
        when(jdbc.query(contains("FROM public_posts p"), any(RowMapper.class),
                any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of(newPostRow(postId, coverImageId)));

        // Carousel image lookup before post delete
        when(jdbc.query(contains("FROM public_post_images"), any(RowMapper.class), eq(postId)))
                .thenReturn(List.of(coverImageId, carouselImageId));

        when(jdbc.update(contains("DELETE FROM public_comments"), eq(postId),
                any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(0);
        when(jdbc.update(contains("DELETE FROM public_posts"), eq(postId),
                any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(1);

        // Image lookup inside sweepUnreferencedImageInTransaction for cover & carousel images
        when(jdbc.query(contains("FROM public_images i"), any(RowMapper.class), eq(coverImageId)))
                .thenReturn(List.of("feed/cover.jpg"));
        when(jdbc.query(contains("FROM public_images i"), any(RowMapper.class), eq(carouselImageId)))
                .thenReturn(List.of("feed/carousel.jpg"));

        when(jdbc.update(contains("DELETE FROM public_images i"), eq(coverImageId))).thenReturn(1);
        when(jdbc.update(contains("DELETE FROM public_images i"), eq(carouselImageId))).thenReturn(1);

        // Unbound image sweep must include NOT EXISTS (... public_post_images ...)
        when(jdbc.query(argThat((String sql) -> sql != null
                        && sql.contains("FROM public_images i")
                        && sql.contains("public_post_images")),
                any(RowMapper.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of());

        RetentionFeedCleaner cleaner = new RetentionFeedCleaner(jdbc, storage, props);
        RetentionJobRunner.JobRunResult result = cleaner.run(false);

        assertThat(result.errors()).isZero();
        // 1 deleted post + 2 deleted image rows (cover + carousel)
        assertThat(result.rowsAffected()).isEqualTo(3);
        assertThat(result.filesDeleted()).isEqualTo(2);

        verify(storage).deleteIfExists("feed/cover.jpg");
        verify(storage).deleteIfExists("feed/carousel.jpg");

        ArgumentCaptor<String> deleteImageSqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(deleteImageSqlCaptor.capture(), eq(carouselImageId));
        assertThat(deleteImageSqlCaptor.getValue()).contains("public_post_images");
    }

    @Test
    public void dryRunUnboundSweepExcludesImagesReferencedByPublicPostImages() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StorageService storage = mock(StorageService.class);
        RetentionProperties props = new RetentionProperties();
        props.setEnabled(true);
        props.setDryRun(true);
        props.setBatchSize(25);

        when(jdbc.queryForObject(contains("FROM public_posts p"), eq(Integer.class),
                any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("FROM public_comments c"), eq(Integer.class),
                any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(0);
        when(jdbc.queryForObject(argThat((String sql) -> sql != null
                        && sql.contains("FROM public_images i")
                        && sql.contains("public_post_images")),
                eq(Integer.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(1);

        RetentionFeedCleaner cleaner = new RetentionFeedCleaner(jdbc, storage, props);
        RetentionJobRunner.JobRunResult result = cleaner.run(true);

        assertThat(result.rowsAffected()).isEqualTo(1);
    }

    @Test
    public void skippedPostDeleteRollsBackChildCommentDeletionWhenPostIsUnhidden() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StorageService storage = mock(StorageService.class);
        RetentionProperties props = new RetentionProperties();
        props.setEnabled(true);
        props.setDryRun(false);
        props.setBatchSize(50);
        UUID postId = UUID.randomUUID();

        when(jdbc.queryForObject(contains("DELETE FROM public_comments"), eq(Integer.class),
                any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(0);
        when(jdbc.query(contains("FROM public_posts p"), any(RowMapper.class),
                any(OffsetDateTime.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of(newPostRow(postId, null)));
        when(jdbc.query(contains("FROM public_post_images"), any(RowMapper.class), eq(postId)))
                .thenReturn(List.of());
        when(jdbc.update(contains("DELETE FROM public_comments"), eq(postId),
                any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(3);
        // Simulates the post being unhidden between the two statements: the
        // guarded post delete no longer matches its predicate.
        when(jdbc.update(contains("DELETE FROM public_posts"), eq(postId),
                any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(0);
        when(jdbc.query(argThat((String sql) -> sql != null
                        && sql.contains("FROM public_images i")
                        && sql.contains("public_post_images")),
                any(RowMapper.class), any(OffsetDateTime.class), anyInt()))
                .thenReturn(List.of());

        AtomicBoolean rolledBack = new AtomicBoolean();
        AbstractPlatformTransactionManager transactionManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                rolledBack.set(true);
            }
        };
        RetentionFeedCleaner cleaner = new RetentionFeedCleaner(jdbc, storage, props);
        RetentionJobRunner.JobRunResult result =
                cleaner.run(new TransactionTemplate(transactionManager), 2000L);

        assertThat(rolledBack).isTrue();
        // A concurrent unhide is a benign skip, not a job error.
        assertThat(result.errors()).isZero();
        assertThat(result.rowsAffected()).isZero();
        assertThat(result.filesDeleted()).isZero();
        verify(storage, org.mockito.Mockito.never()).deleteIfExists(any());
    }

    private static Object newPostRow(UUID postId, UUID coverImageId) {
        try {
            Class<?> rowClass = Class.forName(
                    "com.nexachat.retention.exception.RetentionFeedCleaner$PostRow");
            var ctor = rowClass.getDeclaredConstructor(UUID.class, UUID.class);
            ctor.setAccessible(true);
            return ctor.newInstance(postId, coverImageId);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
