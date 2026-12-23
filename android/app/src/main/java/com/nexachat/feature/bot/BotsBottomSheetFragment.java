package com.nexachat.feature.bot;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.tabs.TabLayout;
import com.nexachat.R;
import com.nexachat.databinding.ItemBotBinding;
import com.nexachat.databinding.SheetBotsBinding;
import com.nexachat.feature.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.inject.Inject;

/**
 * Conversation-scoped Bots sheet: fixed header with Installed and Discover
 * tabs, explicit username-prefix discovery paging, complete current installed
 * command help, and scoped command selection that never enables or sends.
 */
@AndroidEntryPoint
public final class BotsBottomSheetFragment extends NexaBottomSheetFragment {
    public static final String TAG = "conversation_bots";
    public static final String RESULT = "bot_command_selection";
    public static final String CONVERSATION = "conversationId";
    public static final String SESSION = "sessionEpoch";
    public static final String USERNAME = "username";
    public static final String COMMAND = "command";
    private static final int TAB_INSTALLED = 0;
    private static final int TAB_DISCOVER = 1;
    private static final String STATE_EXPANDED = "expandedBot";
    private static final String STATE_TAB = "selectedTab";

    @Inject BotRepository repository;
    private SheetBotsBinding binding;
    private BotsViewModel viewModel;
    private BotRowAdapter adapter;
    private String conversationId;
    private long sessionEpoch;
    @Nullable private String expandedUsername;
    private int selectedTab = TAB_INSTALLED;
    private boolean discoveryRequested;
    @Nullable private BotsViewModel.State previousState;
    @Nullable private BotRepository.Cancellable localMutation;
    @Nullable private String localPendingUsername;
    private boolean localPendingInstalled;
    @Nullable private BotRepository.Failure localError;
    @Nullable private String localRetryUsername;
    private boolean localRetryInstalled;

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
        binding = SheetBotsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        conversationId = requireArguments().getString(CONVERSATION, "");
        sessionEpoch = requireArguments().getLong(SESSION);
        if (savedInstanceState != null) {
            expandedUsername = savedInstanceState.getString(STATE_EXPANDED);
            selectedTab = savedInstanceState.getInt(STATE_TAB, TAB_INSTALLED) == TAB_DISCOVER
                    ? TAB_DISCOVER : TAB_INSTALLED;
        }
        viewModel = new ViewModelProvider(requireParentFragment()).get(BotsViewModel.class);
        ViewCompat.setAccessibilityHeading(binding.botsSheetTitle, true);
        adapter = new BotRowAdapter();
        binding.botsList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.botsList.setAdapter(adapter);
        binding.botsList.setFocusable(false);
        binding.botsSheetClose.setOnClickListener(v -> dismiss());
        binding.botsRetry.setOnClickListener(v -> retryCurrent());
        binding.botsLoadMore.setOnClickListener(v -> loadMoreCurrent());
        binding.botsSearchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                BotsViewModel.State latest = viewModel == null ? null : viewModel.getCurrentState();
                if (latest != null && currentScope(latest)) viewModel.submitDiscoveryQuery();
                return true;
            }
            return false;
        });
        binding.botsSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (binding == null || viewModel == null) return;
                // Draft-only update plus the view model's 300ms coalescing debounce; never per-keystroke network.
                viewModel.scheduleDiscoveryQuery(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        binding.botsTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) {
                selectedTab = tab.getPosition() == TAB_DISCOVER ? TAB_DISCOVER : TAB_INSTALLED;
                expandedUsername = null;
                if (binding == null) return;
                binding.botsSearchLayout.setVisibility(selectedTab == TAB_DISCOVER
                        ? View.VISIBLE : View.GONE);
                BotsViewModel.State latest = viewModel == null ? null : viewModel.getCurrentState();
                if (selectedTab == TAB_DISCOVER && latest != null) ensureDiscoveryLoaded(latest);
                if (latest != null) render(latest);
            }
            @Override public void onTabUnselected(TabLayout.Tab tab) { }
            @Override public void onTabReselected(TabLayout.Tab tab) { }
        });
        applySheetInsets(view);
        binding.botsTabs.selectTab(binding.botsTabs.getTabAt(selectedTab), false);
        binding.botsSearchLayout.setVisibility(selectedTab == TAB_DISCOVER
                ? View.VISIBLE : View.GONE);
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        BotsViewModel.State initial = viewModel.getCurrentState();
        if (currentScope(initial)) viewModel.refresh();
        render(initial);
    }

    private boolean currentScope(@Nullable BotsViewModel.State state) {
        return state != null && Objects.equals(conversationId, state.getConversationId())
                && sessionEpoch == state.getSessionEpoch();
    }

    private void ensureDiscoveryLoaded(BotsViewModel.State state) {
        if (viewModel == null || selectedTab != TAB_DISCOVER || discoveryRequested) return;
        if (!currentScope(state) || !state.sessionActive() || state.getConversationId() == null) return;
        if (state.getDiscovery().getError() != null) {
            discoveryRequested = true;
            return;
        }
        discoveryRequested = true;
        viewModel.submitDiscoveryQuery();
    }

    private void render(@Nullable BotsViewModel.State state) {
        if (binding == null || viewModel == null || adapter == null || state == null) return;
        boolean current = currentScope(state);
        if (!current) {
            cancelLocalMutation();
            localError = null;
            localRetryUsername = null;
            discoveryRequested = false;
        }
        BotsViewModel.State prior = previousState;
        previousState = current ? state : null;
        ConversationBotsDto data = current ? state.getConfirmed() : null;
        if (prior != null && current && prior.isMutating() && !state.isMutating()
                && !state.isLoading() && state.getError() == null && state.isAvailable()
                && currentScope(prior)) {
            BotDto changed = data == null ? null : data.findBot(prior.getPendingUsername());
            if (changed != null && changed.isInstalled() == prior.isPendingInstalled()) {
                announceToggle(changed, prior.getPendingUsername(), prior.isPendingInstalled());
            }
        }

        boolean pending = state.isLoading() || state.isMutating() || localPendingUsername != null;
        boolean canManage = current && state.canManage() && !state.isLoading()
                && localPendingUsername == null;
        boolean useAllowed = current && state.isAvailable() && !pending;
        List<RowModel> rows = current ? buildRows(state, data, canManage, useAllowed) : List.of();

        int scopeRes = 0;
        boolean scopeError = false;
        int statusRes = 0;
        boolean statusError = false;
        int emptyRes = 0;
        boolean showRetry = false;
        boolean showLoadMore = false;
        boolean showProgress = false;
        boolean loadMoreRetry = false;

        if (!current) {
            scopeRes = R.string.bot_discovery_session_changed;
            scopeError = true;
        } else {
            if (state.getError() == BotRepository.Failure.UNAUTHORIZED) {
                scopeRes = R.string.bot_discovery_session_changed;
                scopeError = true;
            } else if (data != null && !state.isAvailable()) {
                scopeRes = unavailableScopeMessage(data, state.getError());
                scopeError = true;
            } else if (data != null && !data.canManage()) {
                scopeRes = R.string.bot_discovery_admin_only;
            } else if (data != null
                    && data.installedCount() >= ConversationBotsDto.MAX_INSTALLED) {
                scopeRes = R.string.bot_owner_limit_chat_bots;
            }
            if (selectedTab == TAB_INSTALLED) {
                if (state.getError() != null) {
                    statusRes = statusMessage(state.getError());
                    statusError = true;
                    showRetry = true;
                } else if (localError != null) {
                    statusRes = statusMessage(localError);
                    statusError = true;
                    showRetry = true;
                }
                if (statusRes == 0 && data == null) statusRes = R.string.bot_loading;
                if (statusRes == 0 && rows.isEmpty() && data != null && state.isAvailable()
                        && state.getError() == null && localError == null) {
                    emptyRes = R.string.bot_discovery_installed_empty;
                }
                showProgress = state.isLoading() || state.isMutating() || localPendingUsername != null;
            } else {
                BotsViewModel.Discovery discovery = state.getDiscovery();
                if (discovery.getError() != null) {
                    statusRes = statusMessage(discovery.getError());
                    statusError = true;
                    showRetry = true;
                } else if (discovery.getLoadMoreError() != null) {
                    statusRes = statusMessage(discovery.getLoadMoreError());
                    statusError = true;
                    loadMoreRetry = true;
                } else if (discovery.isLoading()
                        || (!discoveryRequested && discovery.getItems().isEmpty()
                            && state.sessionActive())) {
                    statusRes = R.string.bot_discovery_searching;
                }
                if (statusRes == 0 && discovery.getItems().isEmpty()) {
                    emptyRes = discovery.getQuery() == null || discovery.getQuery().isEmpty()
                            ? R.string.bot_discovery_catalog_empty
                            : R.string.bot_discovery_no_matches;
                }
                showLoadMore = discovery.hasMore() || discovery.getLoadMoreError() != null;
                showProgress = discovery.isLoading() || discovery.isLoadingMore()
                        || localPendingUsername != null || state.isMutating();
            }
        }

        binding.botsScopeStatus.setVisibility(scopeRes == 0 ? View.GONE : View.VISIBLE);
        if (scopeRes != 0) {
            binding.botsScopeStatus.setText(scopeRes);
            binding.botsScopeStatus.setTextColor(MaterialColors.getColor(binding.botsScopeStatus,
                    scopeError ? com.google.android.material.R.attr.colorError
                            : com.google.android.material.R.attr.colorOnSurfaceVariant));
        }
        binding.botsProgress.setVisibility(showProgress && current ? View.VISIBLE : View.GONE);
        binding.botsStatus.setVisibility(statusRes == 0 ? View.GONE : View.VISIBLE);
        if (statusRes != 0) {
            binding.botsStatus.setText(statusRes);
            binding.botsStatus.setTextColor(MaterialColors.getColor(binding.botsStatus,
                    statusError ? com.google.android.material.R.attr.colorError
                            : com.google.android.material.R.attr.colorOnSurfaceVariant));
        }
        binding.botsRetry.setVisibility(showRetry && current ? View.VISIBLE : View.GONE);
        binding.botsRetry.setEnabled(current && !pending);
        binding.botsEmpty.setVisibility(emptyRes == 0 ? View.GONE : View.VISIBLE);
        if (emptyRes != 0) binding.botsEmpty.setText(emptyRes);
        adapter.submit(rows);
        binding.botsList.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        binding.botsLoadMore.setVisibility(showLoadMore && current ? View.VISIBLE : View.GONE);
        if (showLoadMore && current) {
            binding.botsLoadMore.setText(loadMoreRetry
                    ? R.string.bot_discovery_retry_load_more : R.string.bot_discovery_load_more);
            binding.botsLoadMore.setEnabled(!pending && state.getDiscovery().canLoadMore()
                    && selectedTab == TAB_DISCOVER);
        }
        if (current && selectedTab == TAB_DISCOVER) ensureDiscoveryLoaded(state);
    }

    private int unavailableScopeMessage(ConversationBotsDto data,
                                        @Nullable BotRepository.Failure error) {
        String reason = data.getUnavailableReason();
        if ("E2EE".equals(reason)) return R.string.bot_discovery_unavailable_e2ee;
        if (error == BotRepository.Failure.NOT_MEMBER) return R.string.bot_error_membership;
        if (error == BotRepository.Failure.BLOCKED || "BLOCKED".equals(reason)) {
            return R.string.bot_unavailable_blocked;
        }
        if (error == BotRepository.Failure.NOT_ADMIN) return R.string.bot_discovery_admin_only;
        if (error == BotRepository.Failure.UNAUTHORIZED) {
            return R.string.bot_discovery_session_changed;
        }
        return R.string.bot_commands_unavailable;
    }

    private List<RowModel> buildRows(BotsViewModel.State state, @Nullable ConversationBotsDto data,
                                     boolean canManage, boolean useAllowed) {
        List<RowModel> rows = new ArrayList<>();
        boolean limitReached = data != null
                && data.installedCount() >= ConversationBotsDto.MAX_INSTALLED;
        if (selectedTab == TAB_INSTALLED) {
            if (data == null) return rows;
            for (BotDto bot : data.getBots()) {
                if (bot == null || !bot.isInstalled()) continue;
                rows.add(row(state, bot, canManage, useAllowed, limitReached));
            }
        } else {
            for (BotDto bot : state.getDiscovery().getItems()) {
                if (bot != null) rows.add(row(state, bot, canManage, useAllowed, limitReached));
            }
        }
        return rows;
    }

    private RowModel row(BotsViewModel.State state, BotDto bot, boolean canManage,
                         boolean useAllowed, boolean limitReached) {
        boolean installed = bot.isInstalled();
        boolean enabled = bot.isEnabled();
        boolean expanded = Objects.equals(expandedUsername, bot.getUsername());
        boolean toggleEnabled = canManage && (installed || !limitReached);
        boolean useEnabled = useAllowed && installed && enabled && !bot.getCommands().isEmpty();
        String status = getString(installed ? R.string.bot_installed : R.string.bot_not_installed);
        if (installed && (!enabled || !state.isAvailable())) {
            status = status + " · " + getString(R.string.bot_commands_unavailable);
        }
        String diagnostic = null;
        if (!installed) diagnostic = getString(R.string.bot_enable_to_use);
        else if (!enabled) diagnostic = getString(R.string.bot_commands_unavailable);
        return new RowModel(bot, toggleEnabled, !installed, expanded, useEnabled, status, diagnostic);
    }

    private void toggle(String username) {
        if (binding == null || viewModel == null || username == null) return;
        BotsViewModel.State state = viewModel.getCurrentState();
        if (!currentScope(state) || !state.canManage() || state.isLoading()
                || localPendingUsername != null) return;
        ConversationBotsDto data = state.getConfirmed();
        if (data == null) return;
        BotDto latest = data.findBot(username);
        if (latest == null) {
            for (BotDto item : state.getDiscovery().getItems()) {
                if (item != null && username.equals(item.getUsername())) {
                    latest = item;
                    break;
                }
            }
        }
        if (latest == null) return;
        boolean install = !latest.isInstalled();
        if (install && data.installedCount() >= ConversationBotsDto.MAX_INSTALLED) {
            render(state);
            return;
        }
        if (data.findBot(username) != null) {
            if (!viewModel.setInstalled(username, install)) render(viewModel.getCurrentState());
        } else {
            startLocalMutation(username, install);
        }
    }

    private void startLocalMutation(String username, boolean install) {
        if (repository == null || binding == null || viewModel == null) return;
        BotsViewModel.State state = viewModel.getCurrentState();
        if (!currentScope(state) || !state.canManage() || state.isLoading()
                || localPendingUsername != null) return;
        ConversationBotsDto data = state.getConfirmed();
        if (data == null) return;
        if (install && data.installedCount() >= ConversationBotsDto.MAX_INSTALLED) return;
        localPendingUsername = username;
        localPendingInstalled = install;
        localError = null;
        localRetryUsername = null;
        render(state);
        final long epoch = state.getSessionEpoch();
        final String expectedConversation = conversationId;
        BotRepository.Callback callback = new BotRepository.Callback() {
            @Override public void onSuccess(@NonNull ConversationBotsDto updated) {
                onLocalSuccess(username, install, epoch, expectedConversation, updated);
            }
            @Override public void onFailure(@NonNull BotRepository.Failure failure) {
                onLocalFailure(username, epoch, expectedConversation, failure);
            }
        };
        try {
            localMutation = repository.setInstalled(expectedConversation, username, install, callback);
        } catch (RuntimeException failure) {
            onLocalFailure(username, epoch, expectedConversation, BotRepository.Failure.UNKNOWN);
        }
    }

    private boolean localScopeCurrent(long epoch, String expectedConversation) {
        if (binding == null || viewModel == null || !isAdded()) return false;
        BotsViewModel.State latest = viewModel.getCurrentState();
        return epoch == sessionEpoch && currentScope(latest) && latest.getSessionEpoch() == epoch
                && Objects.equals(expectedConversation, conversationId);
    }

    private void onLocalSuccess(String username, boolean install, long epoch,
                                String expectedConversation, @Nullable ConversationBotsDto updated) {
        if (!localScopeCurrent(epoch, expectedConversation)
                || !Objects.equals(localPendingUsername, username)
                || localPendingInstalled != install) return;
        localMutation = null;
        localPendingUsername = null;
        BotDto bot = updated == null ? null : updated.findBot(username);
        boolean confirmedState = install ? (bot != null && bot.isInstalled())
                : (bot == null || !bot.isInstalled());
        if (confirmedState) announceToggle(bot, username, install);
        // Confirmed whole-set response is authoritative; invalidate so the current scope refetches once.
        viewModel.notifyOwnerMetadataChanged(bot == null ? null : bot.getId());
        render(viewModel.getCurrentState());
    }

    private void onLocalFailure(String username, long epoch, String expectedConversation,
                                @Nullable BotRepository.Failure failure) {
        if (!localScopeCurrent(epoch, expectedConversation)
                || !Objects.equals(localPendingUsername, username)) return;
        localMutation = null;
        localPendingUsername = null;
        localError = failure == null ? BotRepository.Failure.UNKNOWN : failure;
        localRetryUsername = username;
        localRetryInstalled = localPendingInstalled;
        render(viewModel.getCurrentState());
    }

    private void retryCurrent() {
        if (binding == null || viewModel == null) return;
        BotsViewModel.State latest = viewModel.getCurrentState();
        if (!currentScope(latest)) return;
        if (selectedTab == TAB_DISCOVER) {
            BotsViewModel.Discovery discovery = latest.getDiscovery();
            if (discovery.getError() != null) {
                viewModel.retryDiscovery();
                return;
            }
            if (discovery.getLoadMoreError() != null) {
                viewModel.retryDiscoveryLoadMore();
                return;
            }
        }
        if (latest.getError() != null) {
            viewModel.retry();
            return;
        }
        if (localError != null && localRetryUsername != null && localPendingUsername == null) {
            String username = localRetryUsername;
            boolean install = localRetryInstalled;
            localError = null;
            localRetryUsername = null;
            startLocalMutation(username, install);
        }
    }

    private void loadMoreCurrent() {
        if (binding == null || viewModel == null) return;
        BotsViewModel.State latest = viewModel.getCurrentState();
        if (!currentScope(latest) || selectedTab != TAB_DISCOVER) return;
        BotsViewModel.Discovery discovery = latest.getDiscovery();
        if (discovery.getLoadMoreError() != null) {
            viewModel.retryDiscoveryLoadMore();
        } else if (discovery.canLoadMore()) {
            viewModel.loadMoreDiscovery();
        }
    }

    private void toggleCommands(String username) {
        if (binding == null || viewModel == null || username == null) return;
        BotsViewModel.State latest = viewModel.getCurrentState();
        if (!currentScope(latest)) return;
        expandedUsername = Objects.equals(expandedUsername, username) ? null : username;
        render(latest);
    }

    private void select(@Nullable String botId, @Nullable String username, @Nullable String commandName) {
        if (binding == null || viewModel == null || botId == null || username == null
                || commandName == null) return;
        BotsViewModel.State state = viewModel.getCurrentState();
        if (!currentScope(state) || state.isLoading() || state.isMutating()
                || localPendingUsername != null) return;
        ConversationBotsDto data = state.getConfirmed();
        if (data == null || !state.isAvailable()) return;
        // Revalidate latest identity/install/enabled/current command metadata before emitting.
        BotsViewModel.CommandSelection selection = viewModel.selectCommand(
                conversationId, sessionEpoch, botId, username, commandName);
        if (selection == null) return;
        Bundle result = new Bundle();
        result.putString(CONVERSATION, conversationId);
        result.putLong(SESSION, sessionEpoch);
        result.putString(USERNAME, selection.getUsername());
        result.putString(COMMAND, selection.getCommand());
        getParentFragmentManager().setFragmentResult(RESULT, result);
        dismiss();
    }

    private void announceToggle(@Nullable BotDto bot, String username, boolean installed) {
        if (binding == null) return;
        String name = bot != null && bot.getDisplayName() != null && !bot.getDisplayName().isEmpty()
                ? bot.getDisplayName() : username;
        binding.botsList.announceForAccessibility(name + " · "
                + getString(installed ? R.string.bot_installed : R.string.bot_not_installed));
    }

    private int statusMessage(BotRepository.Failure error) {
        return error == BotRepository.Failure.UNAUTHORIZED
                ? R.string.bot_discovery_session_changed : errorMessage(error);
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

    private void cancelLocalMutation() {
        if (localMutation != null) {
            BotRepository.Cancellable handle = localMutation;
            localMutation = null;
            handle.cancel();
        }
        localPendingUsername = null;
        localPendingInstalled = false;
    }

    @Override public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_EXPANDED, expandedUsername);
        outState.putInt(STATE_TAB, selectedTab);
    }

    @Override public void onDestroyView() {
        cancelLocalMutation();
        if (binding != null) binding.botsList.setAdapter(null);
        adapter = null;
        binding = null;
        previousState = null;
        super.onDestroyView();
    }

    private View helpRow(@NonNull Context context, @NonNull BotDto bot,
                         @NonNull BotDto.Command command,
                         @NonNull SlashCommandRules.Candidate candidate, boolean useEnabled) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setMinimumHeight(px(R.dimen.list_item_min_height));
        int padV = px(R.dimen.space_sm);
        container.setPadding(0, padV, 0, padV);
        TextView usage = new TextView(context);
        usage.setText(command.getUsage());
        usage.setTextAppearance(R.style.TextAppearance_NexaChat_TitleMedium);
        usage.setTextColor(MaterialColors.getColor(usage,
                com.google.android.material.R.attr.colorPrimary));
        container.addView(usage, matchWrap());
        TextView description = new TextView(context);
        description.setText(command.getDescription());
        description.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
        description.setTextColor(MaterialColors.getColor(description,
                com.google.android.material.R.attr.colorOnSurfaceVariant));
        container.addView(description, matchWrap());
        MaterialButton use = new MaterialButton(context, null,
                com.google.android.material.R.attr.borderlessButtonStyle);
        use.setText(R.string.bot_use_command);
        use.setContentDescription(context.getString(R.string.bot_use_named,
                candidate.getQualifiedCommand()));
        use.setMinHeight(px(R.dimen.min_touch_target));
        use.setMinimumHeight(px(R.dimen.min_touch_target));
        use.setEnabled(useEnabled);
        use.setOnClickListener(v -> select(candidate.getBotId(), candidate.getUsername(),
                candidate.getCommand()));
        container.addView(use, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return container;
    }

    private int px(int dimension) { return getResources().getDimensionPixelSize(dimension); }
    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static final class RowModel {
        final BotDto bot;
        final boolean toggleEnabled;
        final boolean installAction;
        final boolean expanded;
        final boolean useEnabled;
        final String statusText;
        @Nullable final String helpDiagnostic;

        RowModel(BotDto bot, boolean toggleEnabled, boolean installAction, boolean expanded,
                 boolean useEnabled, String statusText, @Nullable String helpDiagnostic) {
            this.bot = bot;
            this.toggleEnabled = toggleEnabled;
            this.installAction = installAction;
            this.expanded = expanded;
            this.useEnabled = useEnabled;
            this.statusText = statusText;
            this.helpDiagnostic = helpDiagnostic;
        }
    }

    private final class BotRowAdapter extends RecyclerView.Adapter<BotRowHolder> {
        private List<RowModel> rows = List.of();

        void submit(List<RowModel> updated) {
            rows = List.copyOf(updated);
            notifyDataSetChanged();
        }

        @NonNull @Override public BotRowHolder onCreateViewHolder(@NonNull ViewGroup parent,
                                                                    int viewType) {
            return new BotRowHolder(ItemBotBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull BotRowHolder holder, int position) {
            holder.bind(rows.get(position));
        }

        @Override public int getItemCount() { return rows.size(); }
    }

    private final class BotRowHolder extends RecyclerView.ViewHolder {
        private final ItemBotBinding item;

        BotRowHolder(@NonNull ItemBotBinding binding) {
            super(binding.getRoot());
            this.item = binding;
        }

        void bind(@NonNull RowModel row) {
            BotDto bot = row.bot;
            Context context = item.getRoot().getContext();
            String name = bot.getDisplayName() == null ? "" : bot.getDisplayName();
            String username = bot.getUsername() == null ? "" : bot.getUsername();
            item.botItemName.setText(name);
            item.botItemUsername.setText("@" + username);
            item.botItemStatus.setText(row.statusText);
            String description = bot.getDescription() == null ? "" : bot.getDescription();
            item.botItemDescription.setText(description);
            item.botItemDescription.setVisibility(description.isEmpty() ? View.GONE : View.VISIBLE);
            item.botItemToggle.setText(row.installAction ? R.string.bot_enable : R.string.bot_disable);
            item.botItemToggle.setContentDescription(context.getString(
                    row.installAction ? R.string.bot_enable_named : R.string.bot_disable_named,
                    name));
            item.botItemToggle.setEnabled(row.toggleEnabled);
            item.botItemToggle.setOnClickListener(v -> toggle(username));
            item.botItemCommands.setContentDescription(
                    context.getString(R.string.bot_commands_named, name));
            item.botItemCommands.setOnClickListener(v -> toggleCommands(username));
            item.botItemHelp.setVisibility(row.expanded ? View.VISIBLE : View.GONE);
            if (!row.expanded) {
                item.botItemHelpList.removeAllViews();
                item.botItemHelpStatus.setVisibility(View.GONE);
                return;
            }
            item.botItemHelpStatus.setVisibility(row.helpDiagnostic == null
                    ? View.GONE : View.VISIBLE);
            if (row.helpDiagnostic != null) item.botItemHelpStatus.setText(row.helpDiagnostic);
            item.botItemHelpList.removeAllViews();
            for (BotDto.Command command : bot.getCommands()) {
                SlashCommandRules.Candidate candidate = SlashCommandRules.candidate(bot, command);
                if (candidate == null) continue;
                item.botItemHelpList.addView(helpRow(context, bot, command, candidate,
                        row.useEnabled));
            }
        }
    }
}
