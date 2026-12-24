package com.nexachat.notes.scheduler;

import com.nexachat.activity.service.ActivityService;
import com.nexachat.attachment.service.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.List;
import com.nexachat.notes.repository.NotesRepository;
@Component
@Profile("!test")
public class NotesExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(NotesExpiryJob.class);
    private final NotesRepository repository;
    private final ObjectProvider<StorageService> storageService;
    private final ObjectProvider<ActivityService> activityService;

    @Autowired
    public NotesExpiryJob(NotesRepository repository,
                          ObjectProvider<StorageService> storageService,
                          ObjectProvider<ActivityService> activityService) {
        this.repository = repository;
        this.storageService = storageService;
        this.activityService = activityService;
    }

    public NotesExpiryJob(NotesRepository repository, ObjectProvider<StorageService> storageService) {
        this(repository, storageService, null);
    }

    public NotesExpiryJob(NotesRepository repository) {
        this(repository, null);
    }

    @Scheduled(fixedDelayString = "${nexachat.notes.purge-interval-ms:600000}",
            initialDelayString = "${nexachat.notes.purge-interval-ms:600000}")
    public void purgeExpired() {
        Instant now = Instant.now();
        // Remove note-reply activity before the notes disappear so stale
        // snippets cannot linger in the Notification Center (M-08).
        ActivityService activity = activityService == null ? null : activityService.getIfAvailable();
        if (activity != null) {
            try {
                activity.removeExpiredNoteReplies(now);
            } catch (RuntimeException ex) {
                log.warn("Expired note activity cleanup skipped one run ({})",
                        ex.getClass().getSimpleName());
            }
        }
        List<String> expiredKeys = repository.purgeExpiredReturningImageKeys(now);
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
