package com.nexachat.notes;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
@Profile("!test")
public class NotesExpiryJob {
    private final NotesRepository repository;

    public NotesExpiryJob(NotesRepository repository) {
        this.repository = repository;
    }

    @Scheduled(fixedDelayString = "${nexachat.notes.purge-interval-ms:600000}",
            initialDelayString = "${nexachat.notes.purge-interval-ms:600000}")
    public void purgeExpired() {
        repository.purgeExpired(Instant.now());
    }
}
