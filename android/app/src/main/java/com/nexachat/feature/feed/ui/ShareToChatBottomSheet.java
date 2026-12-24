package com.nexachat.feature.feed.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.nexachat.R;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.databinding.SheetShareToChatBinding;
import com.nexachat.feature.chat.adapter.ForwardTargetAdapter;
import com.nexachat.feature.ui.model.ImeInsets;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import com.nexachat.feature.feed.model.ShortVideoLinks;
/**
 * Searchable, avatar-rich target picker for sharing Reels or Feed posts to a conversation,
 * reusing {@link ForwardTargetAdapter} with a one-tap Copy Link option.
 */
public final class ShareToChatBottomSheet extends NexaBottomSheetFragment {

    public static final String TAG = "share_to_chat_sheet";
    public static final String RESULT_KEY = "share_to_chat_result";
    public static final String RESULT_ACTION = "action";
    public static final String RESULT_CONVERSATION_ID = "conversation_id";
    public static final String RESULT_SHARE_TEXT = "share_text";
    public static final String ACTION_CONVERSATION = "conversation";
    public static final String ACTION_COPY = "copy";
    public static final String ACTION_DISMISSED = "dismissed";
    private static final String ARG_SHARE_TEXT = "share_text";
    private static final String ARG_CHAT_IDS = "chat_ids";
    private static final String ARG_CHAT_TYPES = "chat_types";
    private static final String ARG_CHAT_TITLES = "chat_titles";
    private static final String ARG_CHAT_OTHER_NAMES = "chat_other_names";
    private static final String ARG_CHAT_OTHER_AVATARS = "chat_other_avatars";
    private static final String ARG_CHAT_AVATAR_URLS = "chat_avatar_urls";

    private SheetShareToChatBinding binding;
    private List<ConversationSummary> allConversations = List.of();
    private String shareText = "";
    private ForwardTargetAdapter adapter;
    private boolean targetChosen;

    @NonNull
    public static ShareToChatBottomSheet newInstance(
            @NonNull String shareText,
            @NonNull List<ConversationSummary> conversations) {
        ShareToChatBottomSheet sheet = new ShareToChatBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_SHARE_TEXT, shareText);
        ArrayList<String> ids = new ArrayList<>(conversations.size());
        ArrayList<String> types = new ArrayList<>(conversations.size());
        ArrayList<String> titles = new ArrayList<>(conversations.size());
        ArrayList<String> otherNames = new ArrayList<>(conversations.size());
        ArrayList<String> otherAvatars = new ArrayList<>(conversations.size());
        ArrayList<String> avatarUrls = new ArrayList<>(conversations.size());
        for (ConversationSummary item : conversations) {
            ids.add(item.getId());
            types.add(item.getType());
            titles.add(nullToEmpty(item.getTitle()));
            otherNames.add(nullToEmpty(item.getOtherUserName()));
            otherAvatars.add(nullToEmpty(item.getOtherUserAvatar()));
            avatarUrls.add(nullToEmpty(item.getAvatarUrl()));
        }
        args.putStringArrayList(ARG_CHAT_IDS, ids);
        args.putStringArrayList(ARG_CHAT_TYPES, types);
        args.putStringArrayList(ARG_CHAT_TITLES, titles);
        args.putStringArrayList(ARG_CHAT_OTHER_NAMES, otherNames);
        args.putStringArrayList(ARG_CHAT_OTHER_AVATARS, otherAvatars);
        args.putStringArrayList(ARG_CHAT_AVATAR_URLS, avatarUrls);
        sheet.setArguments(args);
        sheet.shareText = shareText;
        sheet.allConversations = new ArrayList<>(conversations);
        return sheet;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Bundle args = getArguments();
        if (args != null) {
            if (shareText.isEmpty()) {
                shareText = args.getString(ARG_SHARE_TEXT, "");
            }
            if (allConversations.isEmpty()) {
                ArrayList<String> ids = args.getStringArrayList(ARG_CHAT_IDS);
                ArrayList<String> types = args.getStringArrayList(ARG_CHAT_TYPES);
                ArrayList<String> titles = args.getStringArrayList(ARG_CHAT_TITLES);
                ArrayList<String> otherNames = args.getStringArrayList(ARG_CHAT_OTHER_NAMES);
                ArrayList<String> otherAvatars = args.getStringArrayList(ARG_CHAT_OTHER_AVATARS);
                ArrayList<String> avatarUrls = args.getStringArrayList(ARG_CHAT_AVATAR_URLS);
                if (ids != null) {
                    List<ConversationSummary> restored = new ArrayList<>(ids.size());
                    for (int i = 0; i < ids.size(); i++) {
                        restored.add(new ConversationSummary(
                                ids.get(i),
                                listItemOr(types, i, "DIRECT"),
                                emptyToNull(listItemOr(titles, i, "")),
                                null, null, null, 0L, 0,
                                emptyToNull(listItemOr(otherNames, i, "")),
                                emptyToNull(listItemOr(otherAvatars, i, "")),
                                emptyToNull(listItemOr(avatarUrls, i, "")),
                                0L, null, null, false, null));
                    }
                    allConversations = restored;
                }
            }
        }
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
    public void onStart() {
        super.onStart();
        android.app.Dialog dialog = getDialog();
        if (dialog instanceof com.google.android.material.bottomsheet.BottomSheetDialog bottomSheetDialog) {
            android.widget.FrameLayout bottomSheet = bottomSheetDialog.findViewById(
                    com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                android.view.ViewGroup.LayoutParams params = bottomSheet.getLayoutParams();
                params.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.8f);
                bottomSheet.setLayoutParams(params);
                bottomSheet.setBackgroundResource(android.R.color.transparent);
            }
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        // SOFT_INPUT_ADJUST_RESIZE already lifts the window above the keyboard; adding ime()
        // padding on top double-lifts and clips the conversation list.
        ImeInsets.applySystemBarBottomPadding(view);
        adapter = new ForwardTargetAdapter(conversationId -> {
            if (targetChosen) {
                return;
            }
            targetChosen = true;
            Bundle result = new Bundle();
            result.putString(RESULT_ACTION, ACTION_CONVERSATION);
            result.putString(RESULT_CONVERSATION_ID, conversationId);
            result.putString(RESULT_SHARE_TEXT, shareText);
            if (!postResult(result)) {
                Bundle navArgs = new Bundle();
                navArgs.putString("conversationId", conversationId);
                navArgs.putString(ShortVideoLinks.ARG_SHARE_LINK, shareText);
                androidx.navigation.NavController nav = null;
                try {
                    nav = NavHostFragment.findNavController(this);
                } catch (IllegalStateException ignored) { }
                if (nav != null && nav.getCurrentDestination() != null) {
                    SafeNavigation.navigateIfAt(
                            nav, nav.getCurrentDestination().getId(), R.id.chatFragment, navArgs, null);
                }
            }
            dismiss();
        });
        binding.shareChatList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.shareChatList.setAdapter(adapter);

        binding.shareChatCopyLink.setVisibility(shareText.isBlank() ? View.GONE : View.VISIBLE);
        binding.shareChatCopyLink.setOnClickListener(ignored -> {
            if (targetChosen) {
                return;
            }
            targetChosen = true;
            Bundle result = new Bundle();
            result.putString(RESULT_ACTION, ACTION_COPY);
            result.putString(RESULT_SHARE_TEXT, shareText);
            if (!postResult(result) && getContext() != null) {
                ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText(
                            getString(R.string.short_video_title), shareText));
                }
            }
            dismiss();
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
    public void onDismiss(@NonNull DialogInterface dialog) {
        if (!targetChosen) {
            Bundle result = new Bundle();
            result.putString(RESULT_ACTION, ACTION_DISMISSED);
            postResult(result);
        }
        super.onDismiss(dialog);
    }

    private boolean postResult(@NonNull Bundle result) {
        if (!isAdded()) {
            return false;
        }
        try {
            getParentFragmentManager().setFragmentResult(RESULT_KEY, result);
            return true;
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    @Override
    public void onDestroyView() {
        if (binding != null) {
            binding.shareChatList.setAdapter(null);
        }
        adapter = null;
        binding = null;
        super.onDestroyView();
    }

    private static String nullToEmpty(@Nullable String value) {
        return value == null ? "" : value;
    }

    @Nullable
    private static String emptyToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static String listItemOr(@Nullable List<String> list, int index, String fallback) {
        if (list == null || index < 0 || index >= list.size()) {
            return fallback;
        }
        String value = list.get(index);
        return value == null ? fallback : value;
    }
}
