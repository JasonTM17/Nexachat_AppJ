package com.nexachat.notes.scheduler;

import com.nexachat.attachment.service.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.notes.repository.NotesRepository;
public class NotesExpiryJobTest {

    @Test
    @SuppressWarnings("unchecked")
    public void purgeExpiredContinuesDeletingRemainingKeysWhenOneDeleteFails() {
        NotesRepository repository = mock(NotesRepository.class);
        StorageService storage = mock(StorageService.class);
        ObjectProvider<StorageService> storageProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        when(repository.purgeExpiredReturningImageKeys(any(Instant.class)))
                .thenReturn(List.of("notes/fail.jpg", "notes/ok.jpg"));
        doThrow(new IllegalStateException("transient storage error"))
                .when(storage).deleteIfExists("notes/fail.jpg");

        NotesExpiryJob job = new NotesExpiryJob(repository, storageProvider);
        job.purgeExpired();

        assertThat(true).isTrue();
        verify(storage).deleteIfExists("notes/fail.jpg");
        verify(storage).deleteIfExists("notes/ok.jpg");
    }
}
