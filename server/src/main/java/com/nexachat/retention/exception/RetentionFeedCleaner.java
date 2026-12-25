package com.nexachat.retention.exception;

import com.nexachat.attachment.service.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.service.RetentionJobRunner;
import com.nexachat.retention.support.RetentionStorageDeleteQueue;
/**
 * Purges public feed rows that are already invisible — soft-deleted by their
 * author or hidden by staff — once the retention window has passed, and sweeps
 * uploads older than the unbound window that no post references: never-bound
 * uploads plus bound ones left behind by a crash between the post delete and
 * the image delete.
 *
 * <p>Deleting a post cascades to its comments and reactions. The post's image
 * row is removed only when no other post references it. Each image row delete
 * commits together with a durable storage-delete queue entry; the stored object
 * is removed only after that commit, so a rollback cannot leave a row whose
 * file is gone. A failed object delete stays queued for the next run. Each
 * image is handled at most once per run, so one failed object delete reports
 * exactly one error.</p>
 */
@Component
@Profile("!test")
public class RetentionFeedCleaner {

    private static final Logger log = LoggerFactory.getLogger(RetentionFeedCleaner.class);

    private static final String POST_PREDICATE = """
            (p.deleted_at IS NOT NULL AND p.deleted_at <= ?)
            OR (p.hidden_at IS NOT NULL AND p.hidden_at <= ?)
            """;

    private static final String COMMENT_PREDICATE = """
            (c.deleted_at IS NOT NULL AND c.deleted_at <= ?)
            OR (c.hidden_at IS NOT NULL AND c.hidden_at <= ?)
            """;

    private static final String UNREFERENCED_IMAGE_PREDICATE = """
            NOT EXISTS (SELECT 1 FROM public_posts p WHERE p.image_id = i.id)
              AND NOT EXISTS (SELECT 1 FROM public_post_images pi WHERE pi.image_id = i.id)
            """;

    private static final String SWEEP_IMAGE_PREDICATE = """
            i.created_at <= ?
            AND %s
            """.formatted(UNREFERENCED_IMAGE_PREDICATE);

    private static final String SELECT_POSTS = """
            SELECT p.id, p.image_id
            FROM public_posts p
            WHERE %s
            ORDER BY COALESCE(p.deleted_at, p.hidden_at), p.id
            LIMIT ?
            FOR UPDATE OF p SKIP LOCKED
            """.formatted(POST_PREDICATE);

    private static final String SELECT_SWEEP_IMAGES = """
            SELECT i.id, i.storage_key
            FROM public_images i
            WHERE %s
            ORDER BY i.created_at, i.id
            LIMIT ?
            FOR UPDATE OF i SKIP LOCKED
            """.formatted(SWEEP_IMAGE_PREDICATE);

    private static final String DELETE_COMMENTS = """
            WITH candidates AS MATERIALIZED (
                SELECT c.ctid
                FROM public_comments c
                WHERE %s
                ORDER BY COALESCE(c.deleted_at, c.hidden_at), c.id
                LIMIT ?
                FOR UPDATE OF c SKIP LOCKED
            ), deleted AS (
                DELETE FROM public_comments target USING candidates c
                WHERE target.ctid = c.ctid
                RETURNING 1
            )
            SELECT count(*) FROM deleted
            """.formatted(COMMENT_PREDICATE);

    private static final String DELETE_IMAGE_IF_UNREFERENCED = """
            DELETE FROM public_images i
            WHERE i.id = ?
              AND %s
            """.formatted(UNREFERENCED_IMAGE_PREDICATE);

    private final JdbcTemplate jdbcTemplate;
    private final StorageService storageService;
    private final RetentionProperties properties;

    public RetentionFeedCleaner(JdbcTemplate jdbcTemplate,
                         StorageService storageService,
                         RetentionProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
        this.properties = properties;
    }

    public RetentionJobRunner.JobRunResult run(boolean dryRun) {
        return run(dryRun, null, 0L, jdbcTemplate, queue(jdbcTemplate));
    }

    /** Dry-run/plain variant on the supplied template (advisory-lock-owning connection). */
    public RetentionJobRunner.JobRunResult run(boolean dryRun, JdbcTemplate jdbc) {
        return run(dryRun, null, 0L, jdbc, queue(jdbc));
    }

    public RetentionJobRunner.JobRunResult run(TransactionTemplate transactionTemplate, long statementTimeoutMs) {
        return run(false, transactionTemplate, statementTimeoutMs, jdbcTemplate, queue(jdbcTemplate));
    }

    /**
     * Runs on a transaction template and template that share the connection
     * owning the retention sweep advisory lock, so no second pooled connection
     * is needed while the lock is held.
     */
    public RetentionJobRunner.JobRunResult run(TransactionTemplate transactionTemplate, long statementTimeoutMs,
                                               JdbcTemplate jdbc) {
        return run(false, transactionTemplate, statementTimeoutMs, jdbc, queue(jdbc));
    }

    private RetentionStorageDeleteQueue queue(JdbcTemplate jdbc) {
        return new RetentionStorageDeleteQueue(jdbc, storageService);
    }

    private RetentionJobRunner.JobRunResult run(
            boolean dryRun, TransactionTemplate transactionTemplate, long statementTimeoutMs,
            JdbcTemplate jdbcTemplate, RetentionStorageDeleteQueue storageDeleteQueue) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        RetentionProperties.PublicFeed config = properties.getJobs().getPublicFeed();
        OffsetDateTime purgeCutoff = now.minusDays(config.getRetentionDays());
        OffsetDateTime unboundCutoff = now.minusHours(config.getUnboundHours());
        int batchSize = properties.getBatchSize();

        if (dryRun) {
            Integer posts = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM (
                        SELECT 1 FROM public_posts p WHERE %s
                        ORDER BY COALESCE(p.deleted_at, p.hidden_at), p.id
                        LIMIT ?
                    ) selected
                    """.formatted(POST_PREDICATE), Integer.class,
                    purgeCutoff, purgeCutoff, batchSize);
            Integer comments = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM (
                        SELECT 1 FROM public_comments c WHERE %s
                        ORDER BY COALESCE(c.deleted_at, c.hidden_at), c.id
                        LIMIT ?
                    ) selected
                    """.formatted(COMMENT_PREDICATE), Integer.class,
                    purgeCutoff, purgeCutoff, batchSize);
            Integer images = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM (
                        SELECT 1 FROM public_images i WHERE %s
                        ORDER BY i.created_at, i.id
                        LIMIT ?
                    ) selected
                    """.formatted(SWEEP_IMAGE_PREDICATE), Integer.class,
                    unboundCutoff, batchSize);
            return new RetentionJobRunner.JobRunResult(
                    count(posts) + count(comments) + count(images), 0, 0);
        }

        int rows = 0;
        int files = 0;
        int errors = 0;
        Set<UUID> handledImages = new HashSet<>();
        int[] retried = storageDeleteQueue.drain("feed/", batchSize);
        files += retried[0];
        errors += retried[1];

        Integer comments = transactionTemplate != null
                ? transactionTemplate.execute(status -> {
                    jdbcTemplate.execute("SET LOCAL statement_timeout = " + statementTimeoutMs);
                    return jdbcTemplate.queryForObject(DELETE_COMMENTS, Integer.class,
                            purgeCutoff, purgeCutoff, batchSize);
                })
                : jdbcTemplate.queryForObject(DELETE_COMMENTS, Integer.class,
                        purgeCutoff, purgeCutoff, batchSize);
        rows += count(comments);

        String selectPostsSql = transactionTemplate == null
                ? SELECT_POSTS
                : """
                    SELECT p.id, p.image_id
                    FROM public_posts p
                    WHERE %s
                    ORDER BY COALESCE(p.deleted_at, p.hidden_at), p.id
                    LIMIT ?
                    """.formatted(POST_PREDICATE);
        List<PostRow> posts = jdbcTemplate.query(selectPostsSql,
                (rs, rowNum) -> new PostRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("image_id", UUID.class)),
                purgeCutoff, purgeCutoff, batchSize);
        for (PostRow post : posts) {
            try {
                // Canonical lock order matching AccountDeletionJdbcSupport.softDeleteFeedContent:
                // lock/delete child public_comments (ORDER BY id FOR UPDATE) BEFORE locking/deleting
                // parent public_posts, avoiding ON DELETE CASCADE lock-order reversals.
                String selectPostImagesSql = """
                        SELECT pi.image_id
                        FROM public_post_images pi
                        WHERE pi.post_id = ?
                        ORDER BY pi.position
                        """;
                String deleteChildCommentsSql = """
                        WITH target_comments AS (
                            SELECT c.id
                            FROM public_comments c
                            JOIN public_posts p ON p.id = c.post_id
                            WHERE c.post_id = ?
                              AND (%s)
                            ORDER BY c.id
                            FOR UPDATE OF c
                        )
                        DELETE FROM public_comments c
                        USING target_comments t
                        WHERE c.id = t.id
                        """.formatted(POST_PREDICATE);
                String deletePostSql = """
                        WITH target AS (
                            SELECT p.ctid
                            FROM public_posts p
                            WHERE p.id = ?
                              AND (%s)
                            FOR UPDATE OF p SKIP LOCKED
                        )
                        DELETE FROM public_posts p
                        USING target t
                        WHERE p.ctid = t.ctid
                        """.formatted(POST_PREDICATE);
                PostPurgeOutcome outcome = transactionTemplate != null
                        ? transactionTemplate.execute(status -> {
                            jdbcTemplate.execute("SET LOCAL statement_timeout = " + statementTimeoutMs);
                            return purgeCommentsAndPostDirect(
                                    selectPostImagesSql, deleteChildCommentsSql, deletePostSql,
                                    post.id(), purgeCutoff, jdbcTemplate);
                        })
                        : purgeCommentsAndPostDirect(
                                selectPostImagesSql, deleteChildCommentsSql, deletePostSql,
                                post.id(), purgeCutoff, jdbcTemplate);
                int deletedPostCount = outcome == null ? 0 : outcome.deletedPosts();
                rows += deletedPostCount;
                if (deletedPostCount > 0) {
                    Set<UUID> postImageIds = new LinkedHashSet<>();
                    if (post.imageId() != null) {
                        postImageIds.add(post.imageId());
                    }
                    if (outcome.carouselImageIds() != null) {
                        postImageIds.addAll(outcome.carouselImageIds());
                    }
                    for (UUID imageId : postImageIds) {
                        if (imageId == null || !handledImages.add(imageId)) {
                            continue;
                        }
                        ImageSweep sweep = transactionTemplate != null
                                ? transactionTemplate.execute(status -> {
                                    jdbcTemplate.execute("SET LOCAL statement_timeout = " + statementTimeoutMs);
                                    return sweepUnreferencedImageInTransaction(imageId, jdbcTemplate, storageDeleteQueue);
                                })
                                : sweepUnreferencedImageInTransaction(imageId, jdbcTemplate, storageDeleteQueue);
                        int[] imageCounts = finishImageSweep(sweep, storageDeleteQueue);
                        rows += imageCounts[0];
                        files += imageCounts[1];
                        errors += imageCounts[2];
                    }
                }
            } catch (PostPurgeSkippedException skipped) {
                // Benign race: the post was unhidden/locked after the candidate
                // scan. The batch transaction already rolled back the child
                // comment deletes; this is not a failure.
                log.info("Retention feed cleanup skipped post {} because it is no longer eligible",
                        post.id());
            } catch (RuntimeException failure) {
                errors++;
                log.warn("Retention feed cleanup skipped one post ({})",
                        failure.getClass().getSimpleName());
            }
        }

        String selectSweepSql = transactionTemplate == null
                ? SELECT_SWEEP_IMAGES
                : """
                    SELECT i.id, i.storage_key
                    FROM public_images i
                    WHERE %s
                    ORDER BY i.created_at, i.id
                    LIMIT ?
                    """.formatted(SWEEP_IMAGE_PREDICATE);
        List<FileRow> images = jdbcTemplate.query(selectSweepSql,
                (rs, rowNum) -> new FileRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("storage_key")),
                unboundCutoff, batchSize);
        for (FileRow image : images) {
            if (!handledImages.add(image.id())) {
                continue;
            }
            try {
                ImageSweep sweep = transactionTemplate != null
                        ? transactionTemplate.execute(status -> {
                            jdbcTemplate.execute("SET LOCAL statement_timeout = " + statementTimeoutMs);
                            return sweepUnreferencedImageInTransaction(image.id(), jdbcTemplate, storageDeleteQueue);
                        })
                        : sweepUnreferencedImageInTransaction(image.id(), jdbcTemplate, storageDeleteQueue);
                int[] counts = finishImageSweep(sweep, storageDeleteQueue);
                rows += counts[0];
                files += counts[1];
                errors += counts[2];
            } catch (RuntimeException failure) {
                errors++;
                log.warn("Retention feed cleanup skipped one image ({})",
                        failure.getClass().getSimpleName());
            }
        }

        return new RetentionJobRunner.JobRunResult(rows, files, errors);
    }

    private PostPurgeOutcome purgeCommentsAndPostDirect(String selectPostImagesSql,
                                                    String deleteChildCommentsSql,
                                                    String deletePostSql,
                                                    UUID postId,
                                                    OffsetDateTime purgeCutoff,
                                                    JdbcTemplate jdbcTemplate) {
        List<UUID> carouselImageIds = jdbcTemplate.query(
                selectPostImagesSql, (rs, rowNum) -> rs.getObject(1, UUID.class), postId);
        jdbcTemplate.update(deleteChildCommentsSql, postId, purgeCutoff, purgeCutoff);
        int deletedPosts = jdbcTemplate.update(deletePostSql, postId, purgeCutoff, purgeCutoff);
        if (deletedPosts != 1) {
            // The post was unhidden/resurrected (or another worker holds its
            // lock) after the predicate scan. Abort the transaction so the
            // child-comment deletes above roll back instead of committing
            // comments for a post that survives.
            throw new PostPurgeSkippedException(postId);
        }
        return new PostPurgeOutcome(deletedPosts, carouselImageIds);
    }

    private ImageSweep sweepUnreferencedImageInTransaction(UUID imageId, JdbcTemplate jdbcTemplate,
                                                           RetentionStorageDeleteQueue storageDeleteQueue) {
        List<String> keys = jdbcTemplate.query("""
                SELECT i.storage_key
                FROM public_images i
                WHERE i.id = ?
                  AND %s
                FOR UPDATE OF i SKIP LOCKED
                """.formatted(UNREFERENCED_IMAGE_PREDICATE), (rs, n) -> rs.getString(1), imageId);
        if (keys.isEmpty()) {
            return ImageSweep.NONE;
        }
        String storageKey = keys.get(0);
        int deleted = jdbcTemplate.update(DELETE_IMAGE_IF_UNREFERENCED, imageId);
        if (deleted != 1) {
            return ImageSweep.NONE;
        }
        storageDeleteQueue.enqueue(storageKey);
        return new ImageSweep(deleted, storageKey);
    }

    private int[] finishImageSweep(ImageSweep sweep, RetentionStorageDeleteQueue storageDeleteQueue) {
        if (sweep == null || sweep.deletedRows() <= 0) {
            return new int[] {0, 0, 0};
        }
        boolean fileDeleted = storageDeleteQueue.deletePending(sweep.storageKey());
        return new int[] {
                sweep.deletedRows(),
                fileDeleted ? 1 : 0,
                fileDeleted ? 0 : 1
        };
    }

    private static int count(Integer value) {
        return value == null ? 0 : value;
    }

    private record PostRow(UUID id, UUID imageId) {
    }

    private record PostPurgeOutcome(int deletedPosts, List<UUID> carouselImageIds) {
    }

    private record FileRow(UUID id, String storageKey) {
    }

    private record ImageSweep(int deletedRows, String storageKey) {
        private static final ImageSweep NONE = new ImageSweep(0, null);
    }

    /** Internal signal that the post row was not deleted; rolls back the batch. */
    private static final class PostPurgeSkippedException extends RuntimeException {
        private PostPurgeSkippedException(UUID postId) {
            super("Retention feed post purge skipped " + postId);
        }
    }
}
