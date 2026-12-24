package com.nexachat.feature.chat.adapter;

import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelStoreOwner;
import androidx.recyclerview.widget.AdapterListUpdateCallback;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupMember;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.ui.MessageActionListener;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;

/**
 * Chat stream adapter with date separators and typed message bubbles.
 *
 * <p>List updates are diffed off the main thread with per-row payloads so a
 * reaction, delivery/status, edited or tombstone change rebinds only the
 * affected part of the row. Adapter-level state changes (translation, chat
 * colour, wallpaper, peer profile, paused reason) also target only affected
 * rows with partial payloads; any unrecognized change falls back to a full
 * bind.
 */
public final class MessageListAdapter
        extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final Executor DIFF_EXECUTOR = Executors.newSingleThreadExecutor(
            runnable -> {
                Thread thread = new Thread(runnable, "chat-message-diff");
                thread.setDaemon(true);
                return thread;
            });

    private static final Executor MAIN_EXECUTOR = command -> {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            command.run();
        } else {
            new Handler(Looper.getMainLooper()).post(command);
        }
    };

    private final MessageBubbleBinder binder;
    private final MessageListDiffCallback diffCallback = new MessageListDiffCallback();
    private final Executor diffExecutor;
    private final Executor mainExecutor;
    private final ListUpdateCallback updateCallback;
    @NonNull private List<MessageListItem> currentList = Collections.emptyList();
    private int diffGeneration;

    @Nullable private String currentUserId;
    private int pausedFailReasonRes;
    @NonNull private ChatColor chatColor = ChatColor.DEFAULT;
    @Nullable private String peerSeenName;
    @Nullable private String peerSeenAvatarUrl;
    private boolean groupChat;
    private boolean wallpaperActive;
    private boolean e2eeEnabled;
    @NonNull private List<GroupMember> groupMembers = List.of();
    @NonNull private ContactDirectory contactDirectory = ContactDirectory.empty();

    public MessageListAdapter(
            @NonNull DateFormat timeFormat,
            @NonNull Function<String, ChatMessage> resolveOriginal,
            @NonNull MessageActionListener actionListener
    ) {
        this(timeFormat, resolveOriginal, actionListener, null, null);
    }

    public MessageListAdapter(
            @NonNull DateFormat timeFormat,
            @NonNull Function<String, ChatMessage> resolveOriginal,
            @NonNull MessageActionListener actionListener,
            @Nullable LifecycleOwner lifecycleOwner,
            @Nullable ViewModelStoreOwner storeOwner
    ) {
        this(timeFormat, resolveOriginal, actionListener, lifecycleOwner, storeOwner,
                new MessageBubbleBinder(timeFormat, resolveOriginal, actionListener,
                        lifecycleOwner, storeOwner),
                DIFF_EXECUTOR, MAIN_EXECUTOR, null);
    }

    /** Test seam: injects synchronous executors and a mock binder without Android loopers. */
    MessageListAdapter(
            @NonNull DateFormat timeFormat,
            @NonNull Function<String, ChatMessage> resolveOriginal,
            @NonNull MessageActionListener actionListener,
            @Nullable LifecycleOwner lifecycleOwner,
            @Nullable ViewModelStoreOwner storeOwner,
            @NonNull MessageBubbleBinder binder,
            @NonNull Executor diffExecutor,
            @NonNull Executor mainExecutor
    ) {
        this(timeFormat, resolveOriginal, actionListener, lifecycleOwner, storeOwner,
                binder, diffExecutor, mainExecutor, null);
    }

    MessageListAdapter(
            @NonNull DateFormat timeFormat,
            @NonNull Function<String, ChatMessage> resolveOriginal,
            @NonNull MessageActionListener actionListener,
            @Nullable LifecycleOwner lifecycleOwner,
            @Nullable ViewModelStoreOwner storeOwner,
            @NonNull MessageBubbleBinder binder,
            @NonNull Executor diffExecutor,
            @NonNull Executor mainExecutor,
            @Nullable ListUpdateCallback updateCallback
    ) {
        this.binder = binder;
        this.diffExecutor = diffExecutor;
        this.mainExecutor = mainExecutor;
        this.updateCallback = updateCallback != null
                ? updateCallback : new AdapterListUpdateCallback(this);
    }

    @Nullable private java.util.Map<String, com.nexachat.feature.chat.viewmodel.TranslationUiState>
            translations = java.util.Map.of();

    /** Submits a new rendered list, diffing asynchronously with partial payloads. */
    public void submitList(@Nullable List<MessageListItem> list) {
        submitList(list, null);
    }

    public void submitList(@Nullable List<MessageListItem> list, @Nullable Runnable commitCallback) {
        final List<MessageListItem> newList = list == null
                ? Collections.emptyList() : new ArrayList<>(list);
        final List<MessageListItem> oldList = currentList;
        final int runGeneration = ++diffGeneration;
        try {
            diffExecutor.execute(() -> {
                DiffUtil.DiffResult result = DiffUtil.calculateDiff(new DiffUtil.Callback() {
                    @Override public int getOldListSize() { return oldList.size(); }
                    @Override public int getNewListSize() { return newList.size(); }

                    @Override
                    public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                        return diffCallback.areItemsTheSame(
                                oldList.get(oldItemPosition), newList.get(newItemPosition));
                    }

                    @Override
                    public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                        return diffCallback.areContentsTheSame(
                                oldList.get(oldItemPosition), newList.get(newItemPosition));
                    }

                    @Nullable
                    @Override
                    public Object getChangePayload(int oldItemPosition, int newItemPosition) {
                        return diffCallback.getChangePayload(
                                oldList.get(oldItemPosition), newList.get(newItemPosition));
                    }
                }, false);
                mainExecutor.execute(() -> {
                    if (runGeneration != diffGeneration) return;
                    currentList = Collections.unmodifiableList(newList);
                    result.dispatchUpdatesTo(updateCallback);
                    if (commitCallback != null) commitCallback.run();
                });
            });
        } catch (RejectedExecutionException ignored) {
            // Adapter teardown raced with a submit; the view is going away.
        }
    }

    @NonNull
    public List<MessageListItem> getCurrentList() {
        return currentList;
    }

    @Override
    public int getItemCount() {
        return currentList.size();
    }

    @NonNull
    MessageListItem getItem(int position) {
        return currentList.get(position);
    }

    public void setCurrentUserId(@Nullable String userId) {
        if (Objects.equals(currentUserId, userId)) return;
        currentUserId = userId;
        binder.setCurrentUserId(userId);
        for (int i = 0; i < currentList.size(); i++) {
            ChatMessage message = messageAt(i);
            if (message != null && !message.getMentions().isEmpty()) {
                updateCallback.onChanged(i, 1, MessageRowPayload.MENTIONS);
            }
        }
    }

    /** Propagates the conversation-level send pause into row binding. */
    public void setPausedFailReason(@StringRes int reasonRes) {
        if (pausedFailReasonRes == reasonRes) return;
        pausedFailReasonRes = reasonRes;
        binder.setPausedFailReason(reasonRes);
        for (int i = 0; i < currentList.size(); i++) {
            ChatMessage message = messageAt(i);
            if (message != null && message.getStatus() == DeliveryStatus.FAILED) {
                updateCallback.onChanged(i, 1, MessageRowPayload.STATUS);
            }
        }
    }

    /** Repaints outgoing bubbles when the Profile chat-color choice changes. */
    public void setChatColor(@NonNull ChatColor color) {
        if (chatColor == color) return;
        chatColor = color;
        binder.setChatColor(color);
        for (int i = 0; i < currentList.size(); i++) {
            ChatMessage message = messageAt(i);
            if (message != null && message.getMine()) {
                updateCallback.onChanged(i, 1, MessageRowPayload.COLORS);
            }
        }
    }

    /** Repaints borderless sticker metadata pills when the conversation wallpaper changes. */
    public void setWallpaperActive(boolean active) {
        if (wallpaperActive == active) return;
        wallpaperActive = active;
        binder.setWallpaperActive(active);
        for (int i = 0; i < currentList.size(); i++) {
            if (messageAt(i) != null) updateCallback.onChanged(i, 1, MessageRowPayload.META);
        }
    }

    /** Repaints location bubbles when the conversation's E2EE state changes. */
    public void setE2eeEnabled(boolean enabled) {
        if (e2eeEnabled == enabled) return;
        e2eeEnabled = enabled;
        binder.setE2eeEnabled(enabled);
        for (int i = 0; i < currentList.size(); i++) {
            ChatMessage message = messageAt(i);
            if (message != null
                    && SharedContent.parse(message.getContent()) instanceof SharedContent.Location) {
                updateCallback.onChanged(i, 1, MessageRowPayload.LOCATION_PRIVACY);
            }
        }
    }

    /** Rebinds sender names and quote authors with the owner's private contact aliases. */
    public void setContactDirectory(@NonNull ContactDirectory directory) {
        ContactDirectory next = directory == null ? ContactDirectory.empty() : directory;
        if (contactDirectory.equals(next)) {
            return;
        }
        contactDirectory = next;
        binder.setContactDirectory(next);
        for (int i = 0; i < currentList.size(); i++) {
            if (messageAt(i) != null) {
                updateCallback.onChanged(i, 1, null);
            }
        }
    }

    public void setGroupMembers(@NonNull List<GroupMember> members) {
        List<GroupMember> copy = List.copyOf(members);
        if (groupMembers.equals(copy)) return;
        groupMembers = copy;
        binder.setGroupMembers(copy);
        for (int i = 0; i < currentList.size(); i++) {
            if (messageAt(i) != null) updateCallback.onChanged(i, 1, MessageRowPayload.SENDER);
        }
    }

    /** Supplies peer avatar metadata so direct-chat Seen receipts show a compact mini peer avatar. */
    public void setPeerSeenProfile(
            @Nullable String peerName, @Nullable String peerAvatarUrl, boolean isGroup) {
        if (Objects.equals(peerSeenName, peerName)
                && Objects.equals(peerSeenAvatarUrl, peerAvatarUrl)
                && groupChat == isGroup) {
            return;
        }
        peerSeenName = peerName;
        peerSeenAvatarUrl = peerAvatarUrl;
        groupChat = isGroup;
        binder.setPeerSeenProfile(peerName, peerAvatarUrl, isGroup);
        for (int i = 0; i < currentList.size(); i++) {
            if (messageAt(i) != null) updateCallback.onChanged(i, 1, MessageRowPayload.SENDER);
        }
    }

    /** Replaces the per-message translation states and rebinds affected rows. */
    public void setTranslations(
            @NonNull java.util.Map<String, com.nexachat.feature.chat.viewmodel.TranslationUiState> next) {
        if (translations.equals(next)) return;
        java.util.Map<String, com.nexachat.feature.chat.viewmodel.TranslationUiState> previous =
                translations;
        translations = next;
        binder.setTranslations(next);
        for (int i = 0; i < currentList.size(); i++) {
            MessageListItem item = currentList.get(i);
            if (item.getKind() != MessageListItem.Kind.MESSAGE) continue;
            ChatMessage message = item.getMessage();
            if (message == null) continue;
            String id = message.getId();
            if (!Objects.equals(previous.get(id), next.get(id))) {
                updateCallback.onChanged(i, 1, MessageRowPayload.TRANSLATION);
            }
        }
    }

    /** Retry callback for failed translations, keyed by message id. */
    public void setTranslationRetry(
            @Nullable Function<String, Boolean> onRetry) {
        binder.setTranslationRetry(onRetry);
    }

    /** Provides the shared OpenGraph repository so plaintext bubbles can render link preview cards. */
    public void setLinkPreviewRepository(
            @Nullable com.nexachat.feature.chat.link.LinkPreviewRepository repository) {
        binder.setLinkPreviewRepository(repository);
    }

    @Nullable
    private ChatMessage messageAt(int position) {
        MessageListItem item = currentList.get(position);
        if (item.getKind() != MessageListItem.Kind.MESSAGE) return null;
        return item.getMessage();
    }

    @Override
    public int getItemViewType(int position) {
        MessageListItem item = getItem(position);
        if (item.getKind() == MessageListItem.Kind.DATE_SEPARATOR) {
            return MessageViewTypeMapper.VIEW_TYPE_DATE_SEPARATOR;
        }
        if (item.getKind() == MessageListItem.Kind.UNREAD_DIVIDER) {
            return MessageViewTypeMapper.VIEW_TYPE_UNREAD_DIVIDER;
        }
        return MessageViewTypeMapper.viewTypeForMessage(item.getMessage());
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        int layout = MessageViewTypeMapper.layoutResForViewType(viewType);
        View row = inflater.inflate(layout, parent, false);
        if (viewType == MessageViewTypeMapper.VIEW_TYPE_DATE_SEPARATOR) {
            return new DateSeparatorViewHolder(row);
        }
        if (viewType == MessageViewTypeMapper.VIEW_TYPE_UNREAD_DIVIDER) {
            return new UnreadDividerViewHolder(row);
        }
        return new MessageViewHolder(row);
    }

    @Override
    public void onBindViewHolder(
            @NonNull RecyclerView.ViewHolder holder,
            int position,
            @NonNull List<Object> payloads) {
        if (payloads.isEmpty() || !(holder instanceof MessageViewHolder messageHolder)) {
            onBindViewHolder(holder, position);
            return;
        }
        MessageListItem item = getItem(position);
        if (item.getKind() != MessageListItem.Kind.MESSAGE || item.getMessage() == null) {
            onBindViewHolder(holder, position);
            return;
        }
        for (Object payload : payloads) {
            if (!(payload instanceof MessageRowPayload)) {
                onBindViewHolder(holder, position);
                return;
            }
        }
        for (Object payload : payloads) {
            binder.bindPartial(messageHolder.rowViews, item, (MessageRowPayload) payload);
        }
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        MessageListItem item = getItem(position);
        if (holder instanceof DateSeparatorViewHolder) {
            String label = item.getDateSeparatorLabel() != null ? item.getDateSeparatorLabel() : "";
            binder.bindDateSeparator(holder.itemView, label);
        } else if (holder instanceof UnreadDividerViewHolder) {
            binder.bindUnreadDivider(holder.itemView, item.getUnreadDividerCount());
        } else if (holder instanceof MessageViewHolder messageHolder) {
            binder.bindMessageRow(messageHolder.rowViews, item);
        }
    }

    static final class MessageViewHolder extends RecyclerView.ViewHolder {
        final MessageRowViews rowViews;

        MessageViewHolder(@NonNull View itemView) {
            super(itemView);
            rowViews = MessageRowViews.of(itemView);
        }
    }

    static final class DateSeparatorViewHolder extends RecyclerView.ViewHolder {
        DateSeparatorViewHolder(@NonNull View itemView) {
            super(itemView);
        }
    }

    static final class UnreadDividerViewHolder extends RecyclerView.ViewHolder {
        UnreadDividerViewHolder(@NonNull View itemView) {
            super(itemView);
        }
    }
}
