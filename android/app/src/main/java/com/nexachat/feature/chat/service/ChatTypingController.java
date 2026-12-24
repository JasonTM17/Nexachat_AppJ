package com.nexachat.feature.chat.service;


import com.nexachat.feature.chat.repository.ChatUiStore;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
import com.nexachat.feature.chat.model.GroupReceiptRules;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.data.model.ReadEvent;
import com.nexachat.data.model.TypingEvent;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Tracks typing scope, outgoing throttling, and independent per-user expiry timers. */
public final class ChatTypingController {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final RealtimeSession session;
    @Nullable private final EphemeralStateRouter ephemeralRouter;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;
    private final MutableLiveData<List<GroupMember>> mutableGroupMembers =
            new MutableLiveData<>(List.of());
    private Set<String> groupTypingIds = Set.of();
    private final Map<String, Disposable> typingTtlDisposables = new LinkedHashMap<>();
    private final Map<String, String> activeTypingUsers = new LinkedHashMap<>();
    private final Map<String, Long> latestTypingVersions = new HashMap<>();
    private long typingEventVersion;
    private long typingLifecycleVersion;
    private long lastTypingSentMs;

    public ChatTypingController(
            String conversationId,
            MessageRepository messageRepository,
            RealtimeSession session,
            @Nullable EphemeralStateRouter ephemeralRouter,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.session = session;
        this.ephemeralRouter = ephemeralRouter;
        this.ui = ui;
        this.disposables = disposables;
    }

    public void observe() {
        disposables.add(messageRepository.getTypingEvents()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onTypingEvent, ui::surfaceStreamFailure));
        if (ephemeralRouter != null) {
            disposables.add(ephemeralRouter.selectionChanges()
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(ignored -> clearTypingIndicator(), ui::surfaceStreamFailure));
        }
    }

    public void syncScope(ConversationSummary conversation) {
        if (ephemeralRouter != null) {
            if (conversation.isGroup()) {
                // Inbox metadata refreshes do not include the member roster.
                ephemeralRouter.setTypingScope(conversationId, groupTypingIds);
            } else if (conversation.getOtherUserId() != null) {
                ephemeralRouter.setTypingScope(conversationId,
                        java.util.Set.of(conversation.getOtherUserId()));
            } else {
                ephemeralRouter.setTypingScope(conversationId, java.util.Set.of());
            }
        }
    }

    public void setMembers(List<GroupMember> members) {
        List<GroupMember> current = mutableGroupMembers.getValue();
        List<GroupMember> merged = GroupReceiptRules.mergeWatermarks(current, members);
        groupTypingIds = merged.stream()
                .map(GroupMember::getUserId)
                .collect(java.util.stream.Collectors.toSet());
        if (!merged.equals(current)) {
            mutableGroupMembers.setValue(merged);
        }
        if (ephemeralRouter != null && ui.current().isGroup()) {
            ephemeralRouter.setTypingScope(conversationId, groupTypingIds);
        }
    }

    public LiveData<List<GroupMember>> members() {
        return mutableGroupMembers;
    }

    /**
     * Folds a realtime read watermark into the loaded group roster. Only a
     * visible (non-null watermark) member of this conversation advances, and
     * only monotonically; the LiveData update re-renders the receipt row.
     */
    public void onReadEvent(@NonNull ReadEvent event, @Nullable String viewerUserId) {
        List<GroupMember> current = mutableGroupMembers.getValue();
        if (current == null || current.isEmpty()) return;
        List<GroupMember> updated = GroupReceiptRules.applyReadEvent(
                current,
                event.getConversationId(),
                conversationId,
                viewerUserId,
                event.getUserId(),
                event.getUpToSeq());
        if (updated != current) {
            mutableGroupMembers.setValue(updated);
        }
    }

    /** Resolve display names from the roster, falling back to named STOMP events. */
    public List<String> typingNames() {
        return typingNames(ContactDirectory.empty());
    }

    /** Resolve roster names with the owner's private contact aliases applied. */
    public List<String> typingNames(@NonNull ContactDirectory directory) {
        ContactDirectory contacts = directory == null ? ContactDirectory.empty() : directory;
        List<String> names = new ArrayList<>();
        List<GroupMember> members = mutableGroupMembers.getValue();
        activeTypingUsers.forEach((id, fallback) -> {
            String name = fallback;
            if (members != null) {
                for (GroupMember member : members) {
                    if (id.equals(member.getUserId()) && !member.getDisplayName().isBlank()) {
                        name = member.getDisplayName();
                        break;
                    }
                }
            }
            String label = contacts.labelFor(id, name == null ? null : name.trim());
            if (label != null && !label.isBlank()) names.add(label.trim());
        });
        return names;
    }

    private void onTypingEvent(TypingEvent event) {
        if (!conversationId.equals(event.getConversationId())) {
            return;
        }
        String typingUser = event.getUserId() == null ? "\u0000" : event.getUserId();
        long eventVersion = ++typingEventVersion;
        latestTypingVersions.put(typingUser, eventVersion);
        if (!event.isActive()) {
            clearTypingUser(typingUser);
            return;
        }
        Long expiresAt = event.getExpiresAtEpochMs();
        long ttlMs = expiresAt == null
                ? ChatViewModel.PEER_TYPING_TTL_MS
                : Math.min(ChatViewModel.PEER_TYPING_TTL_MS, Math.max(0L, expiresAt - System.currentTimeMillis()));
        if (ttlMs <= 0L) {
            clearTypingUser(typingUser);
            return;
        }
        long lifecycleVersion = typingLifecycleVersion;
        disposables.add(messageRepository.isMine(event.getUserId())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(isMine -> {
                    if (isMine || lifecycleVersion != typingLifecycleVersion
                            || !Objects.equals(latestTypingVersions.get(typingUser), eventVersion)) {
                        return;
                    }
                    activeTypingUsers.put(typingUser, event.getDisplayName());
                    ui.update(state -> state.withPeerTyping(true));
                    Disposable oldTimer = typingTtlDisposables.remove(typingUser);
                    if (oldTimer != null) oldTimer.dispose();
                    Disposable timer = Flowable.timer(
                                    ttlMs, TimeUnit.MILLISECONDS, Schedulers.computation())
                            .observeOn(AndroidSchedulers.mainThread())
                            .subscribe(ignored -> expireTypingUser(
                                            typingUser, eventVersion, lifecycleVersion),
                                    ui::surfaceStreamFailure);
                    typingTtlDisposables.put(typingUser, timer);
                    disposables.add(timer);
                }, ui::surfaceStreamFailure));
    }

    public void onInputChange(String value) {
        if (value.isBlank()) clearOwnTypingSignal();
        long now = System.currentTimeMillis();
        if (!value.isBlank() && now - lastTypingSentMs >= ChatViewModel.TYPING_SEND_INTERVAL_MS) {
            lastTypingSentMs = now;
            if (ephemeralRouter != null) ephemeralRouter.sendTyping(conversationId);
            else session.sendTyping(conversationId);
        }
    }

    public void clearOwnTypingSignal() {
        if (ephemeralRouter != null) ephemeralRouter.clearTyping(conversationId);
    }

    private void clearTypingIndicator() {
        typingLifecycleVersion++;
        for (Disposable timer : typingTtlDisposables.values()) timer.dispose();
        typingTtlDisposables.clear();
        activeTypingUsers.clear();
        latestTypingVersions.clear();
        ui.update(state -> state.withPeerTyping(false));
    }

    private void clearTypingUser(String userId) {
        Disposable timer = typingTtlDisposables.remove(userId);
        if (timer != null) timer.dispose();
        activeTypingUsers.remove(userId);
        ui.update(state -> state.withPeerTyping(!activeTypingUsers.isEmpty()));
    }

    private void expireTypingUser(String userId, long eventVersion, long lifecycleVersion) {
        if (lifecycleVersion != typingLifecycleVersion
                || !Objects.equals(latestTypingVersions.get(userId), eventVersion)) return;
        typingTtlDisposables.remove(userId);
        activeTypingUsers.remove(userId);
        ui.update(state -> state.withPeerTyping(!activeTypingUsers.isEmpty()));
    }

    public void clear() {
        clearTypingIndicator();
        if (ephemeralRouter != null) {
            clearOwnTypingSignal();
            ephemeralRouter.clearTypingScope(conversationId);
        }
    }
}
