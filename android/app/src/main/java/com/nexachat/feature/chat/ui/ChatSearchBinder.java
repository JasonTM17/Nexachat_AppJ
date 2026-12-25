package com.nexachat.feature.chat.ui;

import android.content.Context;
import android.view.View;
import com.nexachat.R;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.chat.adapter.MessageListItem;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import com.nexachat.feature.chat.model.ChatSearchState;
import com.nexachat.feature.chat.service.ChatSearchController;
/** Only the view layer maps search states into chat rows and retry affordances. */
public final class ChatSearchBinder {
    private ChatSearchBinder() {}

    public static void clear(FragmentChatBinding binding) {
        binding.chatError.setVisibility(View.GONE);
        binding.emptyState.setVisibility(View.GONE);
        binding.errorState.setVisibility(View.GONE);
        binding.loadingState.setVisibility(View.GONE);
        binding.loadingState.setSkeletonEnabled(true);
        binding.loadingState.setLabel(binding.getRoot().getContext().getString(R.string.chat_loading_messages));
    }

    public static List<MessageListItem> render(FragmentChatBinding binding, ChatSearchState searchState,
            Consumer<String> retry) {
        Context context = binding.getRoot().getContext();
        List<ChatMessage> results = searchState.getResults();
        String trimmedQuery = searchState.getQuery().trim();
        boolean queryReady = trimmedQuery.length() >= ChatSearchController.MIN_SEARCH_CHARS;
        boolean loading = searchState.isLoading();
        boolean hasError = searchState.getError() != null;
        boolean hasResults = !results.isEmpty();
        boolean showLoading = queryReady && loading && !hasResults;
        boolean showEmpty = queryReady && !loading && !hasError && !hasResults;
        boolean showError = queryReady && hasError && !hasResults;

        // Search keeps the labelled spinner; chat history loading owns the skeleton mode.
        binding.loadingState.setSkeletonEnabled(!showLoading);
        binding.loadingState.setVisibility(showLoading ? View.VISIBLE : View.GONE);
        if (showLoading) {
            binding.loadingState.setLabel(context.getString(R.string.search_in_chat_loading));
        }

        binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        if (showEmpty) {
            binding.emptyState.setTitle(context.getString(R.string.search_in_chat_no_results));
            binding.emptyState.setMessage(context.getString(R.string.search_in_chat_empty_hint));
            binding.emptyState.clearAction();
        }

        binding.errorState.setVisibility(showError ? View.VISIBLE : View.GONE);
        binding.chatError.setVisibility(View.GONE);
        if (showError) {
            binding.errorState.setMessage(context.getString(R.string.search_in_chat_error));
            String retryQuery = searchState.getQuery();
            binding.errorState.setOnRetry(() -> retry.accept(retryQuery));
        }

        List<MessageListItem> rows = new ArrayList<>();
        for (ChatMessage message : results) rows.add(MessageListItem.message(message,
                com.nexachat.core.ui.components.MessageGroupPosition.SINGLE, false, false, false));

        binding.messageList.setVisibility(showLoading || showEmpty || showError ? View.GONE : View.VISIBLE);
        return rows;
    }
}
