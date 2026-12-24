package com.nexachat.feature.chat.model;

import android.view.View;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.OneShotPreDrawListener;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.ui.components.DateSeparatorLabels;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.support.MessageJump;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.chat.adapter.MessageListAdapter;
import com.nexachat.feature.chat.adapter.MessageListItem;
import com.nexachat.feature.chat.adapter.MessageListMapper;
import com.nexachat.feature.inbox.viewmodel.InboxUiState;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import com.nexachat.feature.chat.ui.ChatSearchBinder;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** Owns one adapter's history, scroll anchoring, unread divider and jump focus. */
public final class ChatTimeline {
    private final ChatViewModel viewModel;
    private final ChatFeedback feedback;
    private final Supplier<ChatViewModel.UiState> currentState;
    private final Supplier<ConversationSummary> currentConversation;
    private final Supplier<Set<String>> currentStars;
    private final Function<String, ChatMessage> resolveOriginal;
    private final BooleanSupplier searching;
    private final Runnable closeSearch;
    private final Supplier<List<GroupMember>> currentGroupMembers;
    private final Supplier<String> currentUserId;
    private FragmentChatBinding binding;
    private MessageListAdapter adapter;
    private final ChatRowRenderInputs rowRenderInputs = new ChatRowRenderInputs();
    private boolean hasUnreadScanCache;
    @Nullable private List<ChatMessage> cachedScanMessages;
    private boolean cachedScanGroup;
    private long cachedScanPeerReadSeq;
    private long cachedScanPeerDeliveredSeq;
    @Nullable private String cachedScanPulsingMessageId;
    private long cachedScanLocalReadSeq;
    private boolean cachedScanDividerDismissed;
    private int cachedScanInboxUnread;
    @Nullable private Set<String> cachedScanStarredIds;
    private boolean cachedScanHadItems;
    private int cachedScanFirstVisible;
    private int cachedScanLastVisible;
    private long cachedScanDayStart = Long.MIN_VALUE;
    private String cachedScanReceiptSignature = "";
    @Nullable private Long unreadDividerLocalReadSeq;
    private boolean unreadDividerDismissed;
    private boolean unreadDividerWasVisible;
    private int cachedUnreadDividerAdapterPos = -1;
    private int cachedFirstUnreadAdapterPos = -1;
    private static final long JUMP_COMMIT_TIMEOUT_MS = 3000L;
    private static final long JUMP_PULSE_CLEAR_MS = 1200L;
    private String pulsingMessageId;
    @Nullable private String pendingJumpMessageId;
    private final Runnable jumpCommitTimeout = this::onJumpCommitTimeout;
    @Nullable private ChatViewModel.CitationJumpResult pendingCitationFocus;
    @Nullable private ViewTreeObserver citationFocusObserver;
    private final Runnable citationFocusDeadline = this::finishPendingCitationOrRetry;
    // The first draw can run while the closing Ask sheet still owns window focus.
    // Finish as soon as the chat regains it, before opening the IME can recycle the row.
    private final ViewTreeObserver.OnWindowFocusChangeListener citationWindowFocus = hasFocus -> {
        if (hasFocus && binding != null && pendingCitationFocus != null) {
            focusAttachedCitation(binding.messageList, pendingCitationFocus);
        }
    };
    @Nullable private Snackbar jumpProgressSnackbar;

    public ChatTimeline(FragmentChatBinding binding, MessageListAdapter adapter, ChatViewModel viewModel,
            ChatFeedback feedback, Supplier<ChatViewModel.UiState> currentState,
            Supplier<ConversationSummary> currentConversation, Supplier<Set<String>> currentStars,
            Function<String, ChatMessage> resolveOriginal, BooleanSupplier searching, Runnable closeSearch,
            Supplier<List<GroupMember>> currentGroupMembers, Supplier<String> currentUserId) {
        this.binding = binding;
        this.adapter = adapter;
        this.viewModel = viewModel;
        this.feedback = feedback;
        this.currentState = currentState;
        this.currentConversation = currentConversation;
        this.currentStars = currentStars;
        this.resolveOriginal = resolveOriginal;
        this.searching = searching;
        this.closeSearch = closeSearch;
        this.currentGroupMembers = currentGroupMembers;
        this.currentUserId = currentUserId;
    }

    public void detach() {
        clearPendingCitationFocus();
        cancelPendingJump();
        hideJumpProgress();
        hasUnreadScanCache = false;
        cachedScanMessages = null;
        cachedScanStarredIds = null;
        binding = null;
        adapter = null;
    }

    @Nullable public ChatViewModel.CitationJumpResult pendingCitation() {
        return pendingCitationFocus;
    }

    public void submitSearch(ChatSearchState searchState) {
        cancelPendingJump();
        adapter.submitList(ChatSearchBinder.render(binding, searchState, viewModel::search));
        // Restoring the history after a search must resubmit rows even if the data didn't change.
        rowRenderInputs.invalidate();
        hasUnreadScanCache = false;
    }

    public void jumpToMessage(String id) {
        cancelPendingCitationFocus();
        jumpToLoadedMessage(id);
    }

    public void setJumpInFlight(boolean inFlight) {
        if (inFlight) {
            showJumpProgress();
        } else {
            hideJumpProgress();
        }
    }

    public void submitMessages(List<ChatMessage> messages) {
        ChatViewModel.UiState state = currentState.get();
        Set<String> starredIds = currentStars.get();
        LinearLayoutManager manager = (LinearLayoutManager) binding.messageList.getLayoutManager();
        int oldCount = adapter.getItemCount();
        boolean wasAtBottom = manager == null || oldCount == 0 || manager.findLastVisibleItemPosition() >= oldCount - 3;
        String anchorId = null;
        int anchorOffset = 0;
        if (manager != null && oldCount > 0) {
            int anchor = manager.findFirstVisibleItemPosition();
            View anchorView = manager.findViewByPosition(anchor);
            if (anchor >= 0 && anchor < oldCount && anchorView != null) {
                anchorId = adapter.getCurrentList().get(anchor).getStableId();
                anchorOffset = manager.getDecoratedTop(anchorView) - binding.messageList.getPaddingTop();
            }
        }
        long effectivePeerReadSeq = state != null && state.isShowSeen() ? state.getPeerReadSeq() : 0L;
        long localReadSeq = resolveUnreadDividerLocalReadSeq();
        ConversationSummary inboxRow = currentConversation.get();
        int inboxUnread = inboxRow == null ? 0 : inboxRow.getUnreadCount();
        boolean hadItems = oldCount > 0;
        int firstVisible = manager != null && hadItems ? manager.findFirstVisibleItemPosition() : -1;
        int lastVisible = manager != null && hadItems ? manager.findLastVisibleItemPosition() : -1;
        long nowEpochMs = System.currentTimeMillis();
        long dayStart = ChatRowRenderInputs.localDayStartEpochMs(nowEpochMs);
        boolean isGroup = state != null && state.isGroup();
        boolean showSeen = state != null && state.isShowSeen();
        long peerDeliveredSeq = state == null ? 0L : state.getPeerDeliveredSeq();
        String viewerUserId = currentUserId == null ? null : currentUserId.get();
        List<GroupMember> groupMembers = currentGroupMembers == null ? null : currentGroupMembers.get();
        if (groupMembers == null) groupMembers = List.of();
        String receiptSignature = GroupReceiptRules.rosterSignature(
                showSeen, viewerUserId, groupMembers);
        if (hasUnreadScanCache
                && cachedScanMessages == messages
                && cachedScanGroup == isGroup
                && cachedScanPeerReadSeq == effectivePeerReadSeq
                && cachedScanPeerDeliveredSeq == peerDeliveredSeq
                && cachedScanReceiptSignature.equals(receiptSignature)
                && java.util.Objects.equals(cachedScanPulsingMessageId, pulsingMessageId)
                && cachedScanLocalReadSeq == localReadSeq
                && cachedScanDividerDismissed == unreadDividerDismissed
                && cachedScanInboxUnread == inboxUnread
                && java.util.Objects.equals(cachedScanStarredIds, starredIds)
                && cachedScanHadItems == hadItems
                && cachedScanFirstVisible == firstVisible
                && cachedScanLastVisible == lastVisible
                && cachedScanDayStart == dayStart) {
            return;
        }
        hasUnreadScanCache = true;
        cachedScanMessages = messages;
        cachedScanGroup = isGroup;
        cachedScanPeerReadSeq = effectivePeerReadSeq;
        cachedScanPeerDeliveredSeq = peerDeliveredSeq;
        cachedScanReceiptSignature = receiptSignature;
        cachedScanPulsingMessageId = pulsingMessageId;
        cachedScanLocalReadSeq = localReadSeq;
        cachedScanDividerDismissed = unreadDividerDismissed;
        cachedScanInboxUnread = inboxUnread;
        cachedScanStarredIds = starredIds;
        cachedScanHadItems = hadItems;
        cachedScanFirstVisible = firstVisible;
        cachedScanLastVisible = lastVisible;
        cachedScanDayStart = dayStart;
        int unreadBeforeIndex = -1;
        int unreadCount = 0;
        if (localReadSeq >= 0L) {
            unreadCount = UnreadDividerRule.countUnreadIncoming(messages, localReadSeq);
            unreadBeforeIndex = UnreadDividerRule.indexOfFirstUnread(messages, localReadSeq);
        }
        boolean firstUnreadVisible = isFirstUnreadVisible(messages, localReadSeq, manager, oldCount);
        boolean showDivider = localReadSeq >= 0L
                && UnreadDividerRule.shouldShowDivider(
                        unreadCount, unreadDividerDismissed, firstUnreadVisible, inboxUnread);
        int dividerIndex = showDivider ? unreadBeforeIndex : -1;
        int dividerCount = showDivider ? unreadCount : 0;
        if (!rowRenderInputs.requiresRebuild(
                messages,
                isGroup,
                effectivePeerReadSeq,
                peerDeliveredSeq,
                pulsingMessageId,
                dividerIndex,
                dividerCount,
                starredIds,
                nowEpochMs,
                receiptSignature)) {
            return;
        }
        var resources = binding.getRoot().getResources();
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                messages,
                isGroup,
                effectivePeerReadSeq,
                peerDeliveredSeq,
                pulsingMessageId,
                new DateSeparatorLabels(resources.getString(R.string.time_today), resources.getString(R.string.time_yesterday)),
                nowEpochMs,
                dividerIndex,
                dividerCount,
                starredIds,
                showSeen,
                viewerUserId,
                groupMembers);
        cacheUnreadDividerAdapterPositions(rows, messages, localReadSeq);
        String stableAnchor = anchorId;
        int stableAnchorOffset = anchorOffset;
        boolean dividerShown = showDivider;
        adapter.submitList(rows, () -> {
            if (binding == null || rows.isEmpty()) return;
            // A pending jump owns the scroll position: re-rendering for the
            // pulse highlight must not yank the list back under it.
            if (wasAtBottom && pulsingMessageId == null)
                binding.messageList.scrollToPosition(rows.size() - 1);
            else if (stableAnchor != null && pulsingMessageId == null) {
                for (int i = 0; i < rows.size(); i++) if (stableAnchor.equals(rows.get(i).getStableId())) {
                    manager.scrollToPositionWithOffset(i, stableAnchorOffset);
                    break;
                }
            }
            LinearLayoutManager layoutManager = (LinearLayoutManager) binding.messageList.getLayoutManager();
            if (dividerShown && wasAtBottom) {
                binding.messageList.post(() -> {
                    if (binding == null || unreadDividerDismissed) return;
                    if (isFirstUnreadVisible(messages, localReadSeq, layoutManager, adapter.getItemCount())) {
                        submitMessages(messages);
                        return;
                    }
                    updateUnreadDividerReached(layoutManager);
                });
            } else {
                updateUnreadDividerReached(layoutManager);
            }
            scrollToPendingCitation();
            resolvePendingJump();
        });
    }

    public void captureUnreadDividerBaseline(@NonNull InboxUiState inbox, String conversationId) {
        if (unreadDividerLocalReadSeq != null) {
            return;
        }
        ConversationSummary row = null;
        for (ConversationSummary candidate : inbox.getConversations()) {
            if (conversationId.equals(candidate.getId())) {
                row = candidate;
                break;
            }
        }
        long watermark = computeUnreadDividerWatermark(row);
        if (watermark <= 0L) {
            return;
        }
        unreadDividerLocalReadSeq = watermark;
    }

    private long computeUnreadDividerWatermark(@Nullable ConversationSummary row) {
        ChatViewModel.UiState state = currentState.get();
        long inboxSeq = row != null ? row.getMyLastReadSeq() : viewModel.peekMyLastReadSeq();
        Long snapshot = viewModel.getUnreadDividerReadSnapshot();
        if (snapshot != null) {
            inboxSeq = Math.max(inboxSeq, snapshot);
        }
        long memorySeq = viewModel.peekLocalReadSeq();
        List<ChatMessage> messages = state == null ? List.of() : state.getMessages();
        boolean hasMoreOlder = state != null && state.getHasMore();
        return UnreadDividerRule.resolveReadWatermark(inboxSeq, memorySeq, messages, hasMoreOlder);
    }

    private long resolveUnreadDividerLocalReadSeq() {
        if (unreadDividerLocalReadSeq != null) {
            return unreadDividerLocalReadSeq;
        }
        long watermark = computeUnreadDividerWatermark(currentConversation.get());
        if (watermark > 0L) {
            unreadDividerLocalReadSeq = watermark;
            return watermark;
        }
        return -1L;
    }

    private boolean isFirstUnreadVisible(
            @NonNull List<ChatMessage> messages,
            long localReadSeq,
            @Nullable LinearLayoutManager manager,
            int previousItemCount
    ) {
        if (manager == null || previousItemCount <= 0 || localReadSeq < 0L || adapter == null) {
            return false;
        }
        int firstVisible = manager.findFirstVisibleItemPosition();
        int lastVisible = manager.findLastVisibleItemPosition();
        if (firstVisible < 0 || lastVisible < 0) {
            return false;
        }
        List<MessageListItem> current = adapter.getCurrentList();
        for (int i = firstVisible; i <= lastVisible && i < current.size(); i++) {
            MessageListItem item = current.get(i);
            if (item.getKind() == MessageListItem.Kind.MESSAGE
                    && UnreadDividerRule.countsAsUnread(item.getMessage(), localReadSeq)) {
                return true;
            }
        }
        return false;
    }

    public void updateUnreadDividerReached(@Nullable LinearLayoutManager manager) {
        if (unreadDividerDismissed || unreadDividerLocalReadSeq == null || manager == null || binding == null) {
            return;
        }
        int dividerPos = cachedUnreadDividerAdapterPos;
        if (dividerPos < 0) {
            return;
        }
        int firstVisible = manager.findFirstVisibleItemPosition();
        int lastVisible = manager.findLastVisibleItemPosition();
        if (UnreadDividerRule.isDividerAdapterPositionVisible(dividerPos, firstVisible, lastVisible)) {
            unreadDividerWasVisible = true;
            return;
        }
        if (UnreadDividerRule.shouldDismissDivider(
                dividerPos, firstVisible, lastVisible, unreadDividerWasVisible)) {
            unreadDividerDismissed = true;
            submitMessages(currentState.get().getMessages());
        }
    }

    private void cacheUnreadDividerAdapterPositions(
            @NonNull List<MessageListItem> rows,
            @NonNull List<ChatMessage> messages,
            long localReadSeq
    ) {
        cachedUnreadDividerAdapterPos = -1;
        cachedFirstUnreadAdapterPos = -1;
        for (int i = 0; i < rows.size(); i++) {
            MessageListItem row = rows.get(i);
            if (row.getKind() == MessageListItem.Kind.UNREAD_DIVIDER) {
                cachedUnreadDividerAdapterPos = i;
            } else if (row.getKind() == MessageListItem.Kind.MESSAGE
                    && cachedFirstUnreadAdapterPos < 0
                    && UnreadDividerRule.countsAsUnread(row.getMessage(), localReadSeq)) {
                cachedFirstUnreadAdapterPos = i;
            }
        }
    }

    /**
     * Transient progress while a citation or quote target outside the loaded window is
     * paged in: without it the sheet just vanishes and the chat sits silent until the
     * success pulse lands. Dismissed as soon as the jump resolves one way or the other.
     */
    private void showJumpProgress() {
        if (binding == null || jumpProgressSnackbar != null) {
            return;
        }
        jumpProgressSnackbar = feedback.anchoredSnackbar(
                binding.getRoot(), R.string.chat_opening_message, Snackbar.LENGTH_INDEFINITE);
        jumpProgressSnackbar.show();
    }

    private void hideJumpProgress() {
        if (jumpProgressSnackbar != null) {
            jumpProgressSnackbar.dismiss();
            jumpProgressSnackbar = null;
        }
    }

    private void jumpToLoadedMessage(String messageId) {
        if (binding == null || adapter == null) return;
        // Submit once and let the diff commit callback resolve the target row.
        // Timer polling raced the asynchronous diff and could exhaust its
        // attempts before a slow Room emission ever reached the adapter.
        pendingJumpMessageId = messageId;
        pulsingMessageId = messageId;
        binding.messageList.removeCallbacks(jumpCommitTimeout);
        binding.messageList.postDelayed(jumpCommitTimeout, JUMP_COMMIT_TIMEOUT_MS);
        submitMessages(currentState.get().getMessages());
        // The rows may already be committed (e.g. the target arrived before the
        // jump event); the commit callback is not invoked when submit is skipped.
        resolvePendingJump();
    }

    /**
     * Resolves a pending jump from the committed adapter rows. Called both from the
     * submitList commit callback and after an immediate submit (which can be skipped
     * when the render inputs are unchanged).
     */
    private void resolvePendingJump() {
        String target = pendingJumpMessageId;
        if (target == null || binding == null || adapter == null) return;
        if (loadedMessageIndex(target) < 0) return;
        pendingJumpMessageId = null;
        binding.messageList.removeCallbacks(jumpCommitTimeout);
        binding.messageList.post(() -> {
            if (binding == null || adapter == null) return;
            int committedIndex = loadedMessageIndex(target);
            if (committedIndex >= 0) {
                binding.messageList.stopScroll();
                binding.messageList.smoothScrollToPosition(committedIndex);
            }
        });
        binding.messageList.postDelayed(() -> clearMessagePulse(target), JUMP_PULSE_CLEAR_MS);
    }

    /** Bounded fallback: tell the user when the target never reaches the committed rows. */
    private void onJumpCommitTimeout() {
        String target = pendingJumpMessageId;
        if (target == null) return;
        pendingJumpMessageId = null;
        clearMessagePulse(target);
        if (binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.reply_unavailable,
                    Snackbar.LENGTH_LONG).show();
        }
    }

    private void cancelPendingJump() {
        pendingJumpMessageId = null;
        if (binding != null) {
            binding.messageList.removeCallbacks(jumpCommitTimeout);
        }
    }

    private int loadedMessageIndex(@NonNull String messageId) {
        if (adapter == null) return -1;
        for (int index = 0; index < adapter.getItemCount(); index++) {
            ChatMessage candidate = adapter.getCurrentList().get(index).getMessage();
            if (candidate != null && messageId.equals(candidate.getId())) {
                return index;
            }
        }
        return -1;
    }

    public void renderCitationJump(@NonNull ChatViewModel.CitationJumpResult jump) {
        if (binding == null) return;
        cancelPendingJump();
        cancelPendingCitationFocus();
        if (jump.result() != MessageJump.Found.INSTANCE) {
            showCitationJumpFeedback(jump, jump.result() == MessageJump.NotFound.INSTANCE);
            return;
        }
        ChatMessage knownSource = resolveOriginal.apply(jump.messageId());
        if (knownSource != null && knownSource.isDeleted()) {
            showCitationJumpFeedback(jump, true);
            return;
        }
        pendingCitationFocus = jump;
        pulsingMessageId = jump.messageId();
        citationFocusObserver = binding.messageList.getViewTreeObserver();
        citationFocusObserver.addOnWindowFocusChangeListener(citationWindowFocus);
        binding.messageList.postDelayed(citationFocusDeadline, 2500L);
        if (searching.getAsBoolean()) {
            closeSearch.run();
        } else {
            submitMessages(currentState.get().getMessages());
        }
        scrollToPendingCitation();
    }

    private void scrollToPendingCitation() {
        if (binding == null || adapter == null || pendingCitationFocus == null || searching.getAsBoolean()) return;
        ChatViewModel.CitationJumpResult jump = pendingCitationFocus;
        int position = citationPosition(jump.messageId());
        if (position == RecyclerView.NO_POSITION || finishIfCitationWasRecalled(position, jump)) return;
        RecyclerView list = binding.messageList;
        if (!(list.getLayoutManager() instanceof LinearLayoutManager manager)) return;

        list.stopScroll();
        // Leave a little context above the source. Removing the pulse can regroup
        // adjacent bubbles and otherwise push the first line under the toolbar.
        int viewport = Math.max(0, list.getHeight() - list.getPaddingTop() - list.getPaddingBottom());
        int contextOffset = Math.min(viewport / 6, Math.round(72 * list.getResources().getDisplayMetrics().density));
        manager.scrollToPositionWithOffset(position, contextOffset);
        OneShotPreDrawListener.add(list, () -> focusAttachedCitation(list, jump));
    }

    private int citationPosition(String messageId) {
        List<MessageListItem> items = adapter.getCurrentList();
        for (int index = 0; index < items.size(); index++) {
            ChatMessage message = items.get(index).getMessage();
            if (message != null && messageId.equals(message.getId())) return index;
        }
        return RecyclerView.NO_POSITION;
    }

    private boolean focusAttachedCitation(@NonNull RecyclerView list,
            @NonNull ChatViewModel.CitationJumpResult jump) {
        if (binding == null || binding.messageList != list || adapter == null
                || pendingCitationFocus != jump || searching.getAsBoolean() || !list.hasWindowFocus()) return false;
        int position = citationPosition(jump.messageId());
        if (position == RecyclerView.NO_POSITION) return false;
        if (finishIfCitationWasRecalled(position, jump)) return true;
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        if (holder == null || !holder.itemView.isShown() || !focusChatView(holder.itemView)) return false;
        clearPendingCitationFocus();
        list.postDelayed(() -> {
            if (binding != null && binding.messageList == list) clearMessagePulse(jump.messageId());
        }, 1200L);
        return true;
    }

    private boolean finishIfCitationWasRecalled(int position,
            @NonNull ChatViewModel.CitationJumpResult jump) {
        ChatMessage source = adapter.getCurrentList().get(position).getMessage();
        ChatMessage latest = resolveOriginal.apply(jump.messageId());
        // Room retains the tombstone for timeline continuity, so paging can still report Found.
        if ((source == null || !source.isDeleted()) && (latest == null || !latest.isDeleted())) return false;
        cancelPendingCitationFocus();
        showCitationJumpFeedback(jump, true);
        return true;
    }

    private void clearPendingCitationFocus() {
        if (binding != null) binding.messageList.removeCallbacks(citationFocusDeadline);
        // After detachment the list can already return a different observer.
        ViewTreeObserver observer = citationFocusObserver;
        citationFocusObserver = null;
        if (observer != null && observer.isAlive()) {
            observer.removeOnWindowFocusChangeListener(citationWindowFocus);
        }
        pendingCitationFocus = null;
    }

    private void cancelPendingCitationFocus() {
        ChatViewModel.CitationJumpResult jump = pendingCitationFocus;
        clearPendingCitationFocus();
        if (jump != null) clearMessagePulse(jump.messageId());
    }

    private void finishPendingCitationOrRetry() {
        ChatViewModel.CitationJumpResult jump = pendingCitationFocus;
        if (binding != null && jump != null && !focusAttachedCitation(binding.messageList, jump)) {
            clearPendingCitationFocus();
            clearMessagePulse(jump.messageId());
            if (!searching.getAsBoolean()) showCitationJumpFeedback(jump, false);
        }
    }

    private void clearMessagePulse(String messageId) {
        if (!messageId.equals(pulsingMessageId)) return;
        pulsingMessageId = null;
        if (binding != null && adapter != null && !searching.getAsBoolean()) submitMessages(currentState.get().getMessages());
    }

    private void showCitationJumpFeedback(@NonNull ChatViewModel.CitationJumpResult jump,
            boolean unavailable) {
        if (binding == null) return;
        Snackbar notice = feedback.anchoredSnackbar(binding.getRoot(),
                unavailable ? R.string.ask_source_unavailable : R.string.ask_source_load_failed,
                Snackbar.LENGTH_LONG);
        if (!unavailable) {
            notice.setAction(R.string.action_retry,
                    view -> viewModel.jumpToCitation(jump.messageId(), jump.seq()));
        }
        notice.show();
    }

    // After the user closes Ask, restore its opener or follow the selected citation
    // to the exact row (a11y-critical-screens §4.10). Input focus alone cannot
    // move the TalkBack cursor. Never request it for a background window.
    @android.annotation.SuppressLint("AccessibilityFocus")
    public static boolean focusChatView(@NonNull View view) {
        if (!view.isShown() || !view.hasWindowFocus()) return false;
        AccessibilityManager accessibility = view.getContext().getSystemService(AccessibilityManager.class);
        if (accessibility != null && accessibility.isTouchExplorationEnabled()) {
            return view.isAccessibilityFocused() || view.performAccessibilityAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS.getId(), null);
        }
        return view.isInTouchMode() || view.requestFocus();
    }
}
