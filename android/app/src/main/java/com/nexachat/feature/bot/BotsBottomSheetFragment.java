package com.nexachat.feature.bot;

import android.os.Bundle;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import com.nexachat.feature.ui.NexaBottomSheetFragment;
import java.util.Objects;

/** Restorable conversation-scoped catalog, management and command help. */
public final class BotsBottomSheetFragment extends NexaBottomSheetFragment {
    public static final String TAG = "conversation_bots";
    public static final String RESULT = "bot_command_selection";
    public static final String CONVERSATION = "conversationId";
    public static final String SESSION = "sessionEpoch";
    public static final String USERNAME = "username";
    public static final String COMMAND = "command";
    private BotsViewModel viewModel;
    private String conversationId;
    private long sessionEpoch;
    @Nullable private String expandedUsername;
    @Nullable private LinearLayout rows;
    @Nullable private TextView status;
    @Nullable private ProgressBar progress;
    @Nullable private MaterialButton retry;
    @Nullable private BotsViewModel.State previousState;

    public static BotsBottomSheetFragment create(String conversationId, long sessionEpoch) {
        BotsBottomSheetFragment sheet = new BotsBottomSheetFragment();
        Bundle args = new Bundle();
        args.putString(CONVERSATION, conversationId);
        args.putLong(SESSION, sessionEpoch);
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        conversationId = requireArguments().getString(CONVERSATION, "");
        sessionEpoch = requireArguments().getLong(SESSION);
        if (savedInstanceState != null) expandedUsername = savedInstanceState.getString("expandedBot");
        viewModel = new ViewModelProvider(requireParentFragment()).get(BotsViewModel.class);
        LinearLayout root = new LinearLayout(requireContext());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(R.dimen.space_lg), px(R.dimen.space_lg),
                px(R.dimen.space_lg), px(R.dimen.space_lg));
        root.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(getResources().getDisplayMetrics().heightPixels * .75f)));
        LinearLayout header = new LinearLayout(requireContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(getString(R.string.bot_title), R.style.TextAppearance_NexaChat_HeadlineSmall);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton close = button(R.string.bot_close, true);
        close.setContentDescription(getString(R.string.bot_close_accessibility));
        close.setOnClickListener(v -> dismiss());
        header.addView(close);
        root.addView(header, matchWrap());
        root.addView(text(getString(R.string.bot_catalog_hint),
                R.style.TextAppearance_NexaChat_BodyMedium), matchWrap());
        status = text("", R.style.TextAppearance_NexaChat_BodyMedium);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, matchWrap());
        progress = new ProgressBar(requireContext());
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                px(R.dimen.progress_indicator_size), px(R.dimen.progress_indicator_size));
        progressParams.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(progress, progressParams);
        retry = button(R.string.bot_retry, true);
        retry.setOnClickListener(v -> { if (currentScope(viewModel.getCurrentState())) viewModel.retry(); });
        root.addView(retry, matchWrap());
        ScrollView scroll = new ScrollView(requireContext());
        rows = new LinearLayout(requireContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        applySheetInsets(root);
        return root;
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        if (currentScope(viewModel.getCurrentState())) viewModel.refresh();
    }

    private boolean currentScope(BotsViewModel.State state) {
        return Objects.equals(conversationId, state.getConversationId()) && sessionEpoch == state.getSessionEpoch();
    }

    private void render(BotsViewModel.State state) {
        if (rows == null || status == null || progress == null || retry == null) return;
        boolean current = currentScope(state);
        progress.setVisibility(current && (state.isLoading() || state.isMutating()) ? View.VISIBLE : View.GONE);
        retry.setVisibility(current && state.getError() != null ? View.VISIBLE : View.GONE);
        retry.setEnabled(!state.isLoading() && !state.isMutating());
        int message = !current ? R.string.bot_error_session : statusMessage(state);
        status.setText(message == 0 ? "" : getString(message));
        status.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        status.setTextColor(MaterialColors.getColor(status, !current || state.getError() != null
                ? com.google.android.material.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        rows.removeAllViews();
        ConversationBotsDto data = current ? state.getConfirmed() : null;
        BotsViewModel.State prior = previousState;
        previousState = current ? state : null;
        if (data == null) return;
        for (BotDto bot : data.getBots()) {
            LinearLayout card = new LinearLayout(requireContext());
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(0, px(R.dimen.space_md), 0, px(R.dimen.space_sm));
            TextView name = text(bot.getDisplayName(), R.style.TextAppearance_NexaChat_TitleMedium);
            androidx.core.view.ViewCompat.setAccessibilityHeading(name, true);
            card.addView(name, matchWrap());
            card.addView(text("@" + bot.getUsername() + " · " + getString(bot.isInstalled()
                    ? R.string.bot_installed : R.string.bot_not_installed), R.style.TextAppearance_NexaChat_BodyMedium));
            card.addView(text(bot.getDescription(), R.style.TextAppearance_NexaChat_BodyMedium));
            MaterialButton toggle = button(bot.isInstalled() ? R.string.bot_disable : R.string.bot_enable,
                    bot.isInstalled());
            toggle.setContentDescription(getString(bot.isInstalled() ? R.string.bot_disable_named
                    : R.string.bot_enable_named, bot.getDisplayName()));
            toggle.setEnabled(current && state.canManage() && !state.isLoading() && !state.isMutating());
            toggle.setOnClickListener(v -> {
                BotsViewModel.State latest = viewModel.getCurrentState();
                if (currentScope(latest) && latest.canManage() && !latest.isMutating()) {
                    viewModel.setInstalled(bot.getUsername(), !bot.isInstalled());
                }
            });
            card.addView(toggle, matchWrap());
            MaterialButton help = button(R.string.bot_commands, true);
            help.setContentDescription(getString(R.string.bot_commands_named, bot.getDisplayName()));
            help.setOnClickListener(v -> {
                expandedUsername = Objects.equals(expandedUsername, bot.getUsername()) ? null : bot.getUsername();
                render(viewModel.getCurrentState());
            });
            card.addView(help, matchWrap());
            if (Objects.equals(expandedUsername, bot.getUsername())) {
                boolean useEnabled = state.isAvailable() && bot.isInstalled() && !state.isLoading() && !state.isMutating();
                if (!useEnabled) card.addView(text(getString(bot.isInstalled()
                        ? R.string.bot_commands_unavailable : R.string.bot_enable_to_use), R.style.TextAppearance_NexaChat_BodyMedium));
                for (BotDto.Command command : bot.getCommands()) {
                    card.addView(text(command.getUsage(), R.style.TextAppearance_NexaChat_TitleMedium));
                    card.addView(text(command.getDescription(), R.style.TextAppearance_NexaChat_BodyMedium));
                    MaterialButton use = button(R.string.bot_use_command, true);
                    use.setContentDescription(getString(R.string.bot_use_named, "/" + command.getCommand() + "@" + bot.getUsername()));
                    use.setEnabled(useEnabled);
                    use.setOnClickListener(v -> select(bot.getUsername(), command.getCommand()));
                    card.addView(use, matchWrap());
                }
            }
            rows.addView(card, matchWrap());
        }
        if (prior != null && prior.isMutating() && !state.isMutating() && !state.isLoading()
                && state.getError() == null && state.isAvailable() && currentScope(prior)) {
            BotDto changed = data.findBot(prior.getPendingUsername());
            if (changed != null && changed.isInstalled() == prior.isPendingInstalled()) {
                rows.announceForAccessibility(changed.getDisplayName() + " · " + getString(
                        changed.isInstalled() ? R.string.bot_installed : R.string.bot_not_installed));
            }
        }
    }

    private void select(String username, String commandName) {
        BotsViewModel.State state = viewModel.getCurrentState();
        ConversationBotsDto data = state.getConfirmed();
        BotDto bot = data == null ? null : data.findBot(username);
        if (!currentScope(state) || !state.isAvailable() || state.isLoading() || state.isMutating()
                || bot == null || !bot.isInstalled()) return;
        boolean supported = bot.getCommands().stream().anyMatch(c -> commandName.equals(c.getCommand()));
        if (!supported) return;
        Bundle result = new Bundle();
        result.putString(CONVERSATION, conversationId);
        result.putLong(SESSION, sessionEpoch);
        result.putString(USERNAME, username);
        result.putString(COMMAND, commandName);
        getParentFragmentManager().setFragmentResult(RESULT, result);
        dismiss();
    }

    private int statusMessage(BotsViewModel.State state) {
        if (state.getError() != null) return errorMessage(state.getError());
        if (state.getConfirmed() == null) return R.string.bot_loading;
        if (!state.isAvailable()) return "E2EE".equals(state.getConfirmed().getUnavailableReason())
                ? R.string.bot_unavailable_e2ee : R.string.bot_unavailable_blocked;
        if (state.isMutating() || state.isLoading()) return R.string.bot_loading;
        if (state.getConfirmed().getBots().isEmpty()) return R.string.bot_catalog_empty;
        if (!state.getConfirmed().canManage()) return R.string.bot_read_only;
        return state.getConfirmed().getBots().stream().noneMatch(BotDto::isInstalled)
                ? R.string.bot_none_installed : 0;
    }

    public static int errorMessage(BotRepository.Failure error) {
        return switch (error) {
            case OFFLINE -> R.string.bot_error_offline;
            case NOT_MEMBER -> R.string.bot_error_membership;
            case NOT_ADMIN -> R.string.bot_read_only;
            case BLOCKED -> R.string.bot_unavailable_blocked;
            case E2EE -> R.string.bot_unavailable_e2ee;
            case UNAUTHORIZED -> R.string.bot_error_session;
            case RATE_LIMITED -> R.string.bot_error_rate_limit;
            default -> R.string.bot_error_generic;
        };
    }

    private TextView text(CharSequence value, int appearance) {
        TextView text = new TextView(requireContext());
        text.setText(value);
        text.setTextAppearance(appearance);
        boolean primary = appearance == R.style.TextAppearance_NexaChat_HeadlineSmall
                || appearance == R.style.TextAppearance_NexaChat_TitleMedium;
        text.setTextColor(MaterialColors.getColor(text, primary
                ? com.google.android.material.R.attr.colorOnSurface
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        text.setPadding(0, px(R.dimen.space_xs), 0, px(R.dimen.space_xs));
        return text;
    }

    private MaterialButton button(int text, boolean neutral) {
        MaterialButton button = new MaterialButton(requireContext(), null, neutral
                ? com.google.android.material.R.attr.borderlessButtonStyle
                : com.google.android.material.R.attr.materialButtonStyle);
        button.setText(text);
        button.setMinHeight(px(R.dimen.min_touch_target));
        button.setMinimumHeight(px(R.dimen.min_touch_target));
        if (neutral) {
            int foreground = MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnSurface);
            int background = MaterialColors.getColor(button, com.google.android.material.R.attr.colorSurface);
            button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{MaterialColors.layer(background, foreground, .38f), foreground}));
        }
        return button;
    }

    private int px(int dimension) { return getResources().getDimensionPixelSize(dimension); }
    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
    @Override public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("expandedBot", expandedUsername);
    }
    @Override public void onDestroyView() {
        rows = null; status = null; progress = null; retry = null;
        previousState = null;
        super.onDestroyView();
    }
}
