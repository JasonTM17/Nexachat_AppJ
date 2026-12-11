package com.nexachat.notes;

import com.nexachat.attachment.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

@Component
@Profile("!test")
public class NotesExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(NotesExpiryJob.class);
    private final NotesRepository repository;
    private final ObjectProvider<StorageService> storageService;

    @Autowired
    public NotesExpiryJob(NotesRepository repository, ObjectProvider<StorageService> storageService) {
        this.repository = repository;
        this.storageService = storageService;
    }

    public NotesExpiryJob(NotesRepository repository) {
        this(repository, null);
    }

    @Scheduled(fixedDelayString = "${nexachat.notes.purge-interval-ms:600000}",
            initialDelayString = "${nexachat.notes.purge-interval-ms:600000}")
    public void purgeExpired() {
        List<String> expiredKeys = repository.purgeExpiredReturningImageKeys(Instant.now());
        StorageService storage = storageService == null ? null : storageService.getIfAvailable();
        if (storage == null || expiredKeys == null) {
            return;
        }
        for (String key : expiredKeys) {
            if (key != null && !key.isBlank()) {
                try {
                    storage.deleteIfExists(key);
                } catch (RuntimeException ex) {
                    log.warn("Expired note storage cleanup skipped one object ({})",
                            ex.getClass().getSimpleName());
                }
            }
        }
    }
}
