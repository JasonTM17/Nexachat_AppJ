package com.nexachat.core.database;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.database.entity.OutboxEntity;
import com.nexachat.core.database.support.OutboxState;
/** Exercises pendingList ordering against Room's real SQLite query. */
@RunWith(AndroidJUnit4.class)
public final class OutboxDaoOrderingInstrumentedTest {

    @Test
    public void pendingListReturnsOldestFirstForOutOfOrderInserts() {
        Context context = ApplicationProvider.getApplicationContext();
        AppDatabase database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries()
                .build();
        try {
            OutboxDao dao = database.outboxDao();
            dao.insert(row("newest", 300L)).blockingAwait();
            dao.insert(row("oldest", 100L)).blockingAwait();
            dao.insert(row("middle", 200L)).blockingAwait();

            List<String> orderedIds = dao.pendingList("user-1").blockingGet().stream()
                    .map(OutboxEntity::getClientMessageId)
                    .collect(Collectors.toList());
            assertEquals(List.of("oldest", "middle", "newest"), orderedIds);
        } finally {
            database.close();
        }
    }

    @Test
    public void pendingUploadBlocksTheNextSendAndPromotionKeepsItsOwnerAndPosition() {
        Context context = ApplicationProvider.getApplicationContext();
        AppDatabase database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries().build();
        try {
            OutboxDao dao = database.outboxDao();
            dao.insertNew(new OutboxEntity("file-id", "conversation", "FILE", "file.pdf",
                    null, OutboxState.WAITING_UPLOAD, 100L, "{\"mime\":\"application/pdf\"}",
                    "[]", false, "user-1"));
            dao.insert(row("text-id", 200L)).blockingAwait();

            assertTrue(dao.hasEarlierUpload("user-1", "conversation", 200L).blockingGet());
            assertFalse(dao.hasEarlierUpload("user-2", "conversation", 200L).blockingGet());
            assertEquals(List.of(new OutboxDao.StagedUploadRef("user-1", "file-id")), dao.stagedUploadRefs());
            assertEquals(0, dao.markUploadReady("file-id", "user-2", "FILE", "[]"));
            assertEquals(1, dao.markUploadReady("file-id", "user-1", "VIDEO", "[]"));
            assertEquals(0, dao.markUploadReady("file-id", "user-1", "FILE", "[]"));
            assertTrue(dao.stagedUploadRefs().isEmpty());

            List<OutboxEntity> pending = dao.pendingList("user-1").blockingGet();
            assertEquals("file-id", pending.get(0).getClientMessageId());
            assertEquals(OutboxState.UPLOAD_READY, pending.get(0).getState());
            assertEquals("VIDEO", pending.get(0).getType());
            assertEquals("text-id", pending.get(1).getClientMessageId());
            assertTrue(dao.hasEarlierUpload("user-1", "conversation", 200L).blockingGet());
            dao.delete("file-id", "user-1").blockingAwait();
            assertFalse(dao.hasEarlierUpload("user-1", "conversation", 200L).blockingGet());
        } finally {
            database.close();
        }
    }

    @Test
    public void uploadRejectionIsAtomicAndCannotBeRequeuedByAStaleSnapshot() {
        Context context = ApplicationProvider.getApplicationContext();
        AppDatabase database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .allowMainThreadQueries().build();
        try {
            OutboxDao dao = database.outboxDao();
            String oldMetadata = "{\"mime\":\"video/mp4\",\"durationMs\":4000}";
            String rejectedMetadata = "{\"mime\":\"video/mp4\",\"durationMs\":4000,"
                    + "\"uploadRejection\":\"MIME_NOT_ALLOWED\"}";
            dao.insertNew(new OutboxEntity("file-id", "conversation", "VIDEO", "clip.mp4",
                    "reply-id", OutboxState.WAITING_UPLOAD, 100L, oldMetadata,
                    "[]", false, "user-1"));

            assertEquals(0, dao.deleteRejectedUpload("file-id", "user-1", "conversation", 100L, oldMetadata));
            dao.failUpload("file-id", "user-2", rejectedMetadata);
            assertEquals(OutboxState.WAITING_UPLOAD, dao.byId("file-id", "user-1").blockingGet().getState());
            dao.failUpload("file-id", "user-1", null);
            assertEquals(oldMetadata, dao.byId("file-id", "user-1").blockingGet().getAttachmentsJson());
            dao.requeueUpload("file-id", "user-1", OutboxState.FAILED_UPLOAD,
                    100L, oldMetadata, OutboxState.WAITING_UPLOAD, 120L);
            assertEquals(OutboxState.WAITING_UPLOAD, dao.byId("file-id", "user-1").blockingGet().getState());

            dao.failUpload("file-id", "user-1", rejectedMetadata);
            dao.failUpload("file-id", "user-1", null);
            dao.requeueUpload("file-id", "user-1", OutboxState.FAILED_UPLOAD,
                    100L, rejectedMetadata, OutboxState.WAITING_UPLOAD, 130L);
            dao.requeueUpload("file-id", "user-1", OutboxState.FAILED_UPLOAD,
                    120L, oldMetadata, OutboxState.WAITING_UPLOAD, 130L);

            OutboxEntity failed = dao.byId("file-id", "user-1").blockingGet();
            assertEquals(OutboxState.FAILED_UPLOAD, failed.getState());
            assertEquals(rejectedMetadata, failed.getAttachmentsJson());
            assertEquals("clip.mp4", failed.getContent());
            assertEquals("reply-id", failed.getReplyToId());
            assertEquals(120L, failed.getCreatedAt());
            assertTrue(dao.pendingList("user-1").blockingGet().isEmpty());
            assertEquals(List.of(new OutboxDao.StagedUploadRef("user-1", "file-id")), dao.stagedUploadRefs());

            assertEquals(0, dao.deleteRejectedUpload("file-id", "user-2", "conversation", 120L, rejectedMetadata));
            assertEquals(0, dao.deleteRejectedUpload("file-id", "user-1", "other-room", 120L, rejectedMetadata));
            assertEquals(0, dao.deleteRejectedUpload("file-id", "user-1", "conversation", 100L, rejectedMetadata));
            assertEquals(0, dao.deleteRejectedUpload("file-id", "user-1", "conversation", 120L, oldMetadata));
            assertEquals(1, dao.deleteRejectedUpload("file-id", "user-1", "conversation", 120L, rejectedMetadata));
            assertTrue(dao.stagedUploadRefs().isEmpty());
        } finally {
            database.close();
        }
    }

    private static OutboxEntity row(String id, long createdAt) {
        return new OutboxEntity(
                id, "conversation", "TEXT", id, null, OutboxState.SENDING, createdAt,
                "", "[]", false, "user-1");
    }
}
