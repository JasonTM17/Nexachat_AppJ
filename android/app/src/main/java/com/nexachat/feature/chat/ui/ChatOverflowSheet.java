package com.nexachat.feature.chat.ui;


import com.nexachat.feature.chat.model.ChatMenuPolicy;
import com.nexachat.feature.chat.model.ChatMenuPresentation;
import com.nexachat.feature.chat.model.ChatOverflowMetrics;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.TooltipCompat;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.fragment.app.Fragment;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import com.nexachat.databinding.ItemChatMenuQuickActionBinding;
import com.nexachat.databinding.ItemChatMenuRowBinding;
import com.nexachat.databinding.ItemChatMenuSectionBinding;
import com.nexachat.databinding.ItemChatMenuSectionHeaderBinding;
import com.nexachat.databinding.SheetChatOverflowBinding;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import java.util.ArrayList;
import java.util.List;

/**
 * Chat options sheet: drag handle, title with close button, a row of up to four quick actions
 * and the remaining policy actions grouped into tonal sections. Every action the host passes
 * in is shown exactly once and dispatched back through the host's existing menu handler.
 *
 * <p>Action names, label resource ids and the resolved flags travel in the fragment arguments,
 * so the sheet survives configuration changes and usage after process death. The transient
 * {@link ActionListener} routes straight back to the launching chat instance; a recreated sheet
 * falls back to {@link Host} on its parent fragment.
 */
public final class ChatOverflowSheet extends NexaBottomSheetFragment {

    public static final String TAG = "chat_overflow_sheet";

    private static final String ARG_ACTIONS = "actions";
    private static final String ARG_LABELS = "labels";
    private static final String ARG_GROUP = "group";
    private static final String ARG_MUTED = "muted";
    private static final String ARG_ARCHIVED = "archived";
    private static final String ARG_PINNED = "pinned";
    private static final String ARG_E2EE = "e2ee";

    /** Routes an action picked in a recreated sheet back to the chat. */
    interface Host {
        void onChatOverflowActionSelected(
                @NonNull ChatMenuPolicy.Action action,
                @NonNull ChatMenuPolicy.Flags flags);
    }

    /** Routes a pick from the instance the chat just launched. */
    interface ActionListener {
        void onActionSelected(int itemIndex);
    }

    @Nullable
    private ActionListener actionListener;
    private SheetChatOverflowBinding binding;
    private ChatMenuPolicy.Flags flags;
    @NonNull
    private ChatMenuPolicy.Action[] actions = new ChatMenuPolicy.Action[0];

    @NonNull
    static ChatOverflowSheet newInstance(
            @NonNull List<ChatMenuPolicy.Item> items,
            @NonNull ChatMenuPolicy.Flags flags) {
        Bundle args = new Bundle();
        ArrayList<String> actionNames = new ArrayList<>(items.size());
        int[] labels = new int[items.size()];
        for (int i = 0; i < items.size(); i++) {
            actionNames.add(items.get(i).action().name());
            labels[i] = items.get(i).label();
        }
        args.putStringArrayList(ARG_ACTIONS, actionNames);
        args.putIntArray(ARG_LABELS, labels);
        args.putBoolean(ARG_GROUP, flags.group);
        args.putBoolean(ARG_MUTED, flags.muted);
        args.putBoolean(ARG_ARCHIVED, flags.archived);
        args.putBoolean(ARG_PINNED, flags.pinned);
        args.putBoolean(ARG_E2EE, flags.e2ee);
        ChatOverflowSheet sheet = new ChatOverflowSheet();
        sheet.setArguments(args);
        return sheet;
    }

    void setActionListener(@Nullable ActionListener listener) {
        actionListener = listener;
    }

    @Override
    protected void configureSheet(@NonNull BottomSheetDialog dialog) {
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        if (screenHeight > 0) {
            int maxHeight = Math.round(screenHeight * ChatOverflowMetrics.SHEET_MAX_SCREEN_FRACTION);
            dialog.getBehavior().setMaxHeight(maxHeight);
        }
        super.configureSheet(dialog);
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetChatOverflowBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applySheetInsets(view);
        List<ChatMenuPolicy.Item> items = readArguments();
        if (items.isEmpty()) {
            dismissAllowingStateLoss();
            return;
        }
        ViewCompat.setAccessibilityPaneTitle(view, getString(R.string.chat_menu_title));
        ViewCompat.setAccessibilityHeading(binding.chatMenuTitle, true);
        TooltipCompat.setTooltipText(binding.chatMenuClose, getString(R.string.cd_close));
        binding.chatMenuClose.setOnClickListener(ignored -> dismiss());
        binding.chatMenuScroll.setVerticalFadingEdgeEnabled(true);
        binding.chatMenuScroll.setFadingEdgeLength(
                getResources().getDimensionPixelSize(R.dimen.space_md));
        binding.chatMenuScroll.setVerticalScrollBarEnabled(true);
        binding.chatMenuScroll.setScrollbarFadingEnabled(false);

        ChatMenuPresentation.Plan plan = ChatMenuPresentation.plan(items, flags);
        bindQuickActions(plan.quick());
        bindGroups(plan.groups());
        binding.chatMenuScroll.post(this::capScrollHeight);
    }

    @NonNull
    private List<ChatMenuPolicy.Item> readArguments() {
        Bundle args = getArguments() == null ? Bundle.EMPTY : getArguments();
        flags = ChatMenuPolicy.Flags.restore(
                args.getBoolean(ARG_GROUP),
                args.getBoolean(ARG_MUTED),
                args.getBoolean(ARG_ARCHIVED),
                args.getBoolean(ARG_PINNED),
                args.getBoolean(ARG_E2EE));
        ArrayList<String> names = args.getStringArrayList(ARG_ACTIONS);
        int[] labels = args.getIntArray(ARG_LABELS);
        actions = new ChatMenuPolicy.Action[0];
        if (names == null || labels == null || names.size() != labels.length) {
            return List.of();
        }
        int count = names.size();
        ChatMenuPolicy.Action[] restored = new ChatMenuPolicy.Action[count];
        List<ChatMenuPolicy.Item> items = new ArrayList<>(count);
        try {
            for (int i = 0; i < count; i++) {
                restored[i] = ChatMenuPolicy.Action.valueOf(names.get(i));
                items.add(new ChatMenuPolicy.Item(labels[i], restored[i]));
            }
        } catch (IllegalArgumentException unknownAction) {
            return List.of();
        }
        actions = restored;
        return items;
    }

    private void bindQuickActions(@NonNull List<ChatMenuPresentation.Quick> quickActions) {
        binding.chatMenuQuickRow.removeAllViews();
        if (quickActions.isEmpty()) {
            binding.chatMenuQuickRow.setVisibility(View.GONE);
            return;
        }
        binding.chatMenuQuickRow.setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (ChatMenuPresentation.Quick quick : quickActions) {
            ItemChatMenuQuickActionBinding row = ItemChatMenuQuickActionBinding.inflate(
                    inflater, binding.chatMenuQuickRow, false);
            String label = getString(quick.labelRes());
            row.chatMenuQuickIcon.setImageResource(quick.icon());
            row.chatMenuQuickLabel.setText(label);
            row.getRoot().setContentDescription(label);
            TooltipCompat.setTooltipText(row.getRoot(), label);
            row.getRoot().setOnClickListener(ignored -> dispatch(quick.itemIndex()));
            binding.chatMenuQuickRow.addView(row.getRoot());
        }
    }

    private void bindGroups(@NonNull List<ChatMenuPresentation.Group> groups) {
        binding.chatMenuSections.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (ChatMenuPresentation.Group group : groups) {
            ItemChatMenuSectionHeaderBinding header = ItemChatMenuSectionHeaderBinding.inflate(
                    inflater, binding.chatMenuSections, false);
            header.getRoot().setText(group.titleRes());
            header.getRoot().setTextColor(MaterialColors.getColor(header.getRoot(),
                    group.destructiveHeader()
                            ? androidx.appcompat.R.attr.colorError
                            : com.google.android.material.R.attr.colorOnSurfaceVariant));
            ViewCompat.setAccessibilityHeading(header.getRoot(), true);
            binding.chatMenuSections.addView(header.getRoot());

            ItemChatMenuSectionBinding section = ItemChatMenuSectionBinding.inflate(
                    inflater, binding.chatMenuSections, false);
            for (ChatMenuPresentation.Entry entry : group.entries()) {
                ItemChatMenuRowBinding row = ItemChatMenuRowBinding.inflate(
                        inflater, section.getRoot(), false);
                bindRow(row, entry);
                section.getRoot().addView(row.getRoot());
            }
            binding.chatMenuSections.addView(section.getRoot());
        }
    }

    private void bindRow(
            @NonNull ItemChatMenuRowBinding row,
            @NonNull ChatMenuPresentation.Entry entry) {
        ChatMenuPresentation.Spec spec = entry.spec();
        String title = getString(entry.item().label());
        String supporting = spec.supporting() == 0 ? "" : getString(spec.supporting());
        row.chatMenuRowIcon.setImageResource(spec.icon());
        row.chatMenuRowTitle.setText(title);
        if (supporting.isEmpty()) {
            row.chatMenuRowSupporting.setVisibility(View.GONE);
        } else {
            row.chatMenuRowSupporting.setText(supporting);
            row.chatMenuRowSupporting.setVisibility(View.VISIBLE);
        }
        // A real count would be bound here; never show an illustrative placeholder number.
        row.chatMenuRowBadge.setVisibility(View.GONE);

        boolean destructive = spec.destructive();
        row.chatMenuRowIcon.setBackgroundResource(destructive
                ? R.drawable.bg_settings_tile_error
                : R.drawable.bg_quick_action_icon_accent);
        tint(row.chatMenuRowIcon, destructive
                ? androidx.appcompat.R.attr.colorError
                : com.google.android.material.R.attr.colorOnPrimaryContainer);
        row.chatMenuRowTitle.setTextColor(MaterialColors.getColor(row.chatMenuRowTitle,
                destructive
                        ? androidx.appcompat.R.attr.colorError
                        : com.google.android.material.R.attr.colorOnSurface));
        row.chatMenuRowSupporting.setTextColor(MaterialColors.getColor(
                row.chatMenuRowSupporting,
                destructive
                        ? androidx.appcompat.R.attr.colorError
                        : com.google.android.material.R.attr.colorOnSurfaceVariant));
        tint(row.chatMenuRowChevron, destructive
                ? androidx.appcompat.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurfaceVariant);
        row.getRoot().setContentDescription(
                ChatMenuPresentation.rowDescription(title, supporting, ""));
        row.getRoot().setOnClickListener(ignored -> dispatch(entry.itemIndex()));
    }

    private static void tint(@NonNull ImageView icon, int colorAttr) {
        ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(
                MaterialColors.getColor(icon, colorAttr)));
    }

    /** Keeps the sheet under the screen budget; only the grouped list scrolls. */
    private void capScrollHeight() {
        if (binding == null) {
            return;
        }
        ViewGroup scroll = binding.chatMenuScroll;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int chrome = ChatOverflowMetrics.chromeHeightPx(
                binding.getRoot().getHeight(), scroll.getHeight());
        View content = scroll.getChildAt(0);
        int contentHeight = content == null ? 0 : content.getHeight();
        int target = ChatOverflowMetrics.scrollHeightPx(screenHeight, chrome, contentHeight);
        ViewGroup.LayoutParams params = scroll.getLayoutParams();
        if (target > 0 && params.height != target) {
            params.height = target;
            scroll.setLayoutParams(params);
            Dialog dialog = getDialog();
            if (dialog instanceof BottomSheetDialog bottomSheetDialog) {
                FrameLayout sheet = bottomSheetDialog.findViewById(
                        com.google.android.material.R.id.design_bottom_sheet);
                if (sheet != null) {
                    sheet.requestLayout();
                }
                bottomSheetDialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
            }
        }
    }

    private void dispatch(int itemIndex) {
        if (itemIndex < 0 || itemIndex >= actions.length) {
            return;
        }
        ChatMenuPolicy.Action action = actions[itemIndex];
        ChatMenuPolicy.Flags snapshot = flags;
        ActionListener listener = actionListener;
        Fragment parent = getParentFragment();
        Host host = parent instanceof Host ? (Host) parent : null;
        dismiss();
        if (listener != null) {
            listener.onActionSelected(itemIndex);
        } else if (host != null) {
            host.onChatOverflowActionSelected(action, snapshot);
        }
    }

    @Override
    public void onDestroyView() {
        binding = null;
        actionListener = null;
        super.onDestroyView();
    }
}
