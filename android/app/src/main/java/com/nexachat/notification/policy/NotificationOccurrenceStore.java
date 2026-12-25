package com.nexachat.notification.policy;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import javax.inject.Inject;
import javax.inject.Singleton;
/** Keeps a bounded 30-day occurrence ledger without storing raw account/message identifiers. */
@Singleton
public final class NotificationOccurrenceStore implements NotificationOccurrenceLedger {
    private static final String PREFS_NAME = "notification_occurrences";
    private static final String KEY_PREFIX = "occurrence.";
    private static final String KEY_SEQ_PREFIX = "delivered_seq.";
    private static final long RETENTION_MS = 30L * 24L * 60L * 60L * 1_000L;
    private static final int MAX_ENTRIES = 1_000;

    private final SharedPreferences preferences;

    @Inject
    public NotificationOccurrenceStore(@ApplicationContext @NonNull Context context) {
        preferences = context.getApplicationContext().getSharedPreferences(
                PREFS_NAME, Context.MODE_PRIVATE);
    }

    @Override
    public synchronized boolean isDelivered(String occurrenceKey) {
        if (occurrenceKey == null || occurrenceKey.isBlank()) return false;
        long now = System.currentTimeMillis();
        long previous = preferences.getLong(KEY_PREFIX + digest(occurrenceKey), 0L);
        return previous > now - RETENTION_MS;
    }

    @Override
    public synchronized boolean isMessageDelivered(
            String recipientId, String conversationId, long sequence) {
        if (recipientId == null || recipientId.isBlank()
                || conversationId == null || conversationId.isBlank() || sequence <= 0L) {
            return false;
        }
        return preferences.getLong(sequenceKey(recipientId, conversationId), 0L) >= sequence;
    }

    @Override
    public synchronized boolean deliverMessageOnce(
            String recipientId, String conversationId, long sequence,
            String occurrenceKey, BooleanSupplier publish) {
        if (recipientId == null || recipientId.isBlank()
                || conversationId == null || conversationId.isBlank() || sequence <= 0L) {
            return deliverOnce(occurrenceKey, publish);
        }
        String seqKey = sequenceKey(recipientId, conversationId);
        long highest = preferences.getLong(seqKey, 0L);
        if (highest >= sequence) {
            // A newer message in this conversation was already notified; consume
            // this stale occurrence without calling publish so it cannot overwrite
            // the newer notification or re-alert.
            return true;
        }
        boolean delivered = deliverOnce(occurrenceKey, publish);
        if (delivered && sequence > highest) {
            if (!preferences.edit().putLong(seqKey, sequence).commit()) {
                throw new IllegalStateException("Could not persist notification sequence");
            }
        }
        return delivered;
    }

    /** Watermarks are scoped per signed-in recipient and conversation, never global. */
    private static String sequenceKey(String recipientId, String conversationId) {
        return KEY_SEQ_PREFIX + digest(recipientId + "\n" + conversationId);
    }

    @Override
    public synchronized boolean deliverOnce(String occurrenceKey, BooleanSupplier publish) {
        if (occurrenceKey == null || occurrenceKey.isBlank()) return false;
        long now = System.currentTimeMillis();
        String storedKey = KEY_PREFIX + digest(occurrenceKey);
        long previous = preferences.getLong(storedKey, 0L);
        if (previous > now - RETENTION_MS) return true;

        if (!publish.getAsBoolean()) return false;
        SharedPreferences.Editor editor = preferences.edit().putLong(storedKey, now);
        prune(editor, now);
        if (!editor.commit()) {
            throw new IllegalStateException("Could not persist notification occurrence");
        }
        return true;
    }

    private void prune(SharedPreferences.Editor editor, long now) {
        List<Map.Entry<String, Long>> entries = new ArrayList<>();
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            if (!entry.getKey().startsWith(KEY_PREFIX) || !(entry.getValue() instanceof Long timestamp)) {
                continue;
            }
            if (timestamp <= now - RETENTION_MS) {
                editor.remove(entry.getKey());
            } else {
                entries.add(Map.entry(entry.getKey(), timestamp));
            }
        }
        entries.sort(Comparator.comparingLong(Map.Entry::getValue));
        int excess = entries.size() - MAX_ENTRIES + 1;
        for (int i = 0; i < excess; i++) {
            editor.remove(entries.get(i).getKey());
        }
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
