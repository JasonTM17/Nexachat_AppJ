package com.nexachat.feature.feed;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.nexachat.R;
import com.nexachat.data.ConversationSummary;
import com.nexachat.databinding.SheetShareToChatBinding;
import com.nexachat.feature.chat.adapter.ForwardTargetAdapter;
import com.nexachat.feature.ui.NexaBottomSheetFragment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Searchable, avatar-rich target picker for sharing Reels or Feed posts to a conversation,
 * reusing {@link ForwardTargetAdapter} with a one-tap Copy Link option.
 */
public final class ShareToChatBottomSheet extends NexaBottomSheetFragment {

    public static final String TAG = "share_to_chat_sheet";

    public interface Listener {
        void onConversationChosen(@NonNull String conversationId, @NonNull String shareText);
        void onCopyShareText(@NonNull String shareText);
    }

    private SheetShareToChatBinding binding;
    private List<ConversationSummary> allConversations = List.of();
    private String shareText = "";
    @Nullable private Listener listener;
    private ForwardTargetAdapter adapter;

    @NonNull
    public static ShareToChatBottomSheet newInstance(
            @NonNull String shareText,
            @NonNull List<ConversationSummary> conversations,
            @NonNull Listener listener) {
        ShareToChatBottomSheet sheet = new ShareToChatBottomSheet();
        sheet.shareText = shareText;
        sheet.allConversations = new ArrayList<>(conversations);
        sheet.listener = listener;
        return sheet;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetShareToChatBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        adapter = new ForwardTargetAdapter(conversationId -> {
            dismiss();
            if (listener != null) {
                listener.onConversationChosen(conversationId, shareText);
            }
        });
        binding.shareChatList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.shareChatList.setAdapter(adapter);

        binding.shareChatCopyLink.setVisibility(shareText.isBlank() ? View.GONE : View.VISIBLE);
        binding.shareChatCopyLink.setOnClickListener(ignored -> {
            dismiss();
            if (listener != null) {
                listener.onCopyShareText(shareText);
            }
        });

        binding.shareChatSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable editable) {
                applyFilter(editable == null ? "" : editable.toString());
            }
        });
        applyFilter("");
    }

    private void applyFilter(@NonNull String query) {
        if (binding == null) return;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        List<ConversationSummary> filtered;
        if (needle.isEmpty()) {
            filtered = allConversations;
        } else {
            filtered = new ArrayList<>();
            for (ConversationSummary item : allConversations) {
                String name = item.getDisplayName();
                if (name != null && name.toLowerCase(Locale.ROOT).contains(needle)) {
                    filtered.add(item);
                }
            }
        }
        adapter.submitList(filtered);
        if (filtered.isEmpty()) {
            binding.shareChatEmpty.setText(allConversations.isEmpty()
                    ? R.string.short_video_no_chats
                    : R.string.share_chat_no_matches);
            binding.shareChatEmpty.setVisibility(View.VISIBLE);
        } else {
            binding.shareChatEmpty.setVisibility(View.GONE);
        }
    }

    @Override
    public void onDestroyView() {
        binding = null;
        super.onDestroyView();
    }
}
