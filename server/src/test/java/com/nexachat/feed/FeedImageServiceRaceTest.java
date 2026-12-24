package com.nexachat.feed;

import com.nexachat.attachment.support.MultipartTempDirectory;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.FeedImageFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
public class FeedImageServiceRaceTest {

    @Test
    public void bindTransactionAcquiresLockAndReChecksUnboundLimitToCloseToctouRace() {
        FeedStore store = mock(FeedStore.class);
        FeedRateLimits rateLimits = mock(FeedRateLimits.class);
        StorageService storage = mock(StorageService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> txProvider = mock(ObjectProvider.class);
        when(txProvider.getObject()).thenReturn(new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() { return new Object(); }
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {}
            @Override
            protected void doCommit(DefaultTransactionStatus status) {}
            @Override
            protected void doRollback(DefaultTransactionStatus status) {}
        });

        UUID ownerId = UUID.randomUUID();
        // First pre-check passes (19), then concurrent upload brings count to 20 before bind TX acquires lock.
        when(store.countUnboundImages(ownerId)).thenReturn(19, 20);
        byte[] png = FeedImageFixtures.png();
        when(storage.storeStillImage(anyString(), any()))
                .thenReturn(new StorageService.StoredFile("feed/race.png", png.length, "image/png"));

        FeedImageService service = new FeedImageService(
                store, rateLimits, storage, new UploadAdmission(2, 100), new MultipartTempDirectory(""),
                Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneOffset.UTC), txProvider);
        MockMultipartFile file = new MockMultipartFile("file", "race.png", "image/png", png);

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.upload(ownerId, file, 10, 10));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        verify(store).lockUnboundImageQuota(ownerId);
        verify(storage).deleteIfExists("feed/race.png");
    }
}
