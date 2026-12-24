package com.nexachat.feature.shortcut;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.Person;
import androidx.core.content.LocusIdCompat;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.notification.ui.NotificationOpenActivity;
import com.nexachat.notification.policy.NotificationWorkRequest;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Mirrors top conversations into long-lived dynamic shortcuts with {@link Person} +
 * {@link LocusIdCompat} so launcher long-presses, Bubbles (API 30+), and share targets stay
 * bound to valid session epochs.
 */
@Singleton
public final class ConversationShortcuts {

    private static final String ID_PREFIX = "conv:";
    private static final int MAX_SHORTCUTS = 4;
    private static final int ICON_SIZE_PX = 108;

    private final Context context;
    private final TokenRefresher tokenRefresher;
    private final CompositeDisposable shortcutWrites = new CompositeDisposable();
    private final Scheduler lane = Schedulers.from(Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "conversation-shortcuts");
        thread.setDaemon(true);
        return thread;
    }));
    @Nullable private String lastSignature;

    @Inject
    public ConversationShortcuts(
            @ApplicationContext Context context,
            TokenRefresher tokenRefresher) {
        this.context = Objects.requireNonNull(context, "context");
        this.tokenRefresher = Objects.requireNonNull(tokenRefresher, "tokenRefresher");
    }

    @NonNull
    public static String shortcutId(@NonNull String conversationId) {
        return ID_PREFIX + conversationId;
    }

    /** Top conversations for the launcher: pinned first, then activity; archived excluded. */
    @NonNull
    public static List<ConversationSummary> selectTargets(
            @NonNull List<ConversationSummary> all, int max) {
        if (max <= 0) {
            return List.of();
        }
        List<ConversationSummary> eligible = new ArrayList<>(all.size());
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (ConversationSummary conversation : all) {
            if (conversation.isArchived() || !seen.add(conversation.getId())) {
                continue;
            }
            eligible.add(conversation);
        }
        eligible.sort(ConversationSummary.INBOX_COMPARATOR);
        return eligible.size() <= max ? eligible : eligible.subList(0, max);
    }

    /** Republishes long-lived launcher shortcuts from the current inbox snapshot off the main thread. */
    public void publish(
            @Nullable String recipientId,
            @NonNull List<ConversationSummary> conversations) {
        List<ConversationSummary> snapshot = List.copyOf(conversations);
        Completable.fromAction(() -> {
            long epoch = tokenRefresher.sessionEpoch();
            if (recipientId == null || recipientId.isBlank() || epoch <= 0L
                    || !tokenRefresher.isSessionCurrent(epoch)) {
                clearInternal();
                return;
            }
            int max = Math.min(MAX_SHORTCUTS,
                    ShortcutManagerCompat.getMaxShortcutCountPerActivity(context));
            List<ConversationSummary> targets = selectTargets(snapshot, max);
            String signature = signature(recipientId, epoch, targets);
            synchronized (this) {
                if (signature.equals(lastSignature)) {
                    return;
                }
            }
            List<ShortcutInfoCompat> shortcuts = new ArrayList<>(targets.size());
            for (int rank = 0; rank < targets.size(); rank++) {
                ConversationSummary conversation = targets.get(rank);
                String label = conversation.getDisplayName().isBlank()
                        ? context.getString(R.string.chat_title)
                        : conversation.getDisplayName();
                IconCompat icon = loadCircularIcon(
                        conversation.getDisplayAvatar(), conversation.isGroup());
                shortcuts.add(buildConversationShortcut(
                        context,
                        recipientId,
                        epoch,
                        conversation.getId(),
                        label,
                        icon,
                        rank));
            }
            try {
                ShortcutManagerCompat.enableShortcuts(context, shortcuts);
            } catch (IllegalArgumentException | IllegalStateException ignored) {
            }
            try {
                ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts);
                synchronized (this) {
                    lastSignature = signature;
                }
            } catch (IllegalArgumentException | IllegalStateException ignored) {
            }
        }).subscribeOn(lane).subscribe(() -> { }, ignored -> { }, shortcutWrites);
    }

    /**
     * Synchronously pushes or refreshes a single long-lived conversation shortcut so Bubbles
     * and MessagingStyle notifications always have a valid {@link ShortcutInfoCompat} target.
     */
    @NonNull
    public IconCompat pushConversationShortcutSync(
            @NonNull String recipientId,
            long sessionEpoch,
            @NonNull String conversationId,
            @NonNull String displayName,
            @Nullable String avatarUrl,
            boolean isGroup) {
        IconCompat icon = loadCircularIcon(avatarUrl, isGroup);
        String label = displayName.isBlank() ? context.getString(R.string.chat_title) : displayName;
        ShortcutInfoCompat shortcut = buildConversationShortcut(
                context, recipientId, sessionEpoch, conversationId, label, icon, 0);
        try {
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
        }
        return icon;
    }

    /** Builds one long-lived shortcut with {@link Person} and {@link LocusIdCompat}. */
    @NonNull
    public static ShortcutInfoCompat buildConversationShortcut(
            @NonNull Context context,
            @NonNull String recipientId,
            long sessionEpoch,
            @NonNull String conversationId,
            @NonNull String label,
            @NonNull IconCompat icon,
            int rank) {
        String id = shortcutId(conversationId);
        Intent intent = new Intent(context, NotificationOpenActivity.class)
                .setAction(Intent.ACTION_VIEW);
        NotificationWorkRequest.shortcut(recipientId, sessionEpoch, conversationId)
                .putInIntent(intent);
        Person person = new Person.Builder()
                .setKey(id)
                .setName(label)
                .setIcon(icon)
                .build();
        return new ShortcutInfoCompat.Builder(context, id)
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(icon)
                .setPerson(person)
                .setLocusId(new LocusIdCompat(conversationId))
                .setLongLived(true)
                .setIntent(intent)
                .setRank(rank)
                .build();
    }

    /** Removes dynamic shortcuts and marks pinned copies as disabled on session end. */
    public void clear() {
        Completable.fromAction(this::clearInternal)
                .subscribeOn(lane)
                .subscribe(() -> { }, ignored -> { }, shortcutWrites);
    }

    private IconCompat loadCircularIcon(@Nullable String avatarUrl, boolean isGroup) {
        String absolute = AppConfig.absoluteMediaUrl(avatarUrl);
        if (absolute != null) {
            try {
                Bitmap bitmap = Glide.with(context)
                        .asBitmap()
                        .load(absolute)
                        .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                        .circleCrop()
                        .submit(ICON_SIZE_PX, ICON_SIZE_PX)
                        .get(1200, TimeUnit.MILLISECONDS);
                if (bitmap != null) {
                    return IconCompat.createWithAdaptiveBitmap(bitmap);
                }
            } catch (Throwable ignored) {
                // Fall back to crisp vector asset icon when offline or under unit tests.
            }
        }
        return IconCompat.createWithResource(
                context, isGroup ? R.drawable.ic_people : R.drawable.ic_person_outline);
    }

    private void clearInternal() {
        try {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
        }
        try {
            List<String> pinnedIds = new ArrayList<>();
            for (ShortcutInfoCompat shortcut : ShortcutManagerCompat.getShortcuts(
                    context, ShortcutManagerCompat.FLAG_MATCH_PINNED)) {
                if (shortcut.getId().startsWith(ID_PREFIX)) {
                    pinnedIds.add(shortcut.getId());
                }
            }
            if (!pinnedIds.isEmpty()) {
                ShortcutManagerCompat.disableShortcuts(context, pinnedIds,
                        context.getString(R.string.shortcut_disabled_signed_out));
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
        }
        synchronized (this) {
            lastSignature = null;
        }
    }

    private static String signature(
            @NonNull String recipientId, long epoch,
            @NonNull List<ConversationSummary> targets) {
        StringBuilder builder = new StringBuilder(recipientId)
                .append('|').append(epoch);
        for (ConversationSummary conversation : targets) {
            builder.append('|').append(conversation.getId())
                    .append(':').append(conversation.getDisplayName())
                    .append(':').append(conversation.getDisplayAvatar())
                    .append(':').append(conversation.isGroup() ? 'g' : 'd');
        }
        return builder.toString();
    }
}
