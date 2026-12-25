package com.nexachat.feature.bot.owner.ui;


import com.nexachat.feature.bot.owner.adapter.BotOwnerListAdapter;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.nexachat.R;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.databinding.FragmentMyBotsBinding;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.Mutation;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.List;

/**
 * Native owner bot list reached from Profile. It renders the scoped owner view
 * model's confirmed list, loading/empty/error/retry/load-more states and opens
 * the real management destination with only the bot UUID argument. Owner
 * creation and its one-time receipt stay in the same activity-scoped owner view
 * model; the list refreshes once a create operation completes or an uncertain
 * create is reconciled from the confirmed list.
 */
@AndroidEntryPoint
public final class MyBotsFragment extends Fragment {

    private FragmentMyBotsBinding binding;
    private MyBotsViewModel viewModel;
    private BotOwnerListAdapter adapter;
    private long observedSessionEpoch = Long.MIN_VALUE;
    private boolean initialListRequested;
    @Nullable private Mutation lastPendingMutation;
    private boolean lastCreateUncertain;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentMyBotsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(MyBotsViewModel.class);
        binding.myBotsToolbar.setTitle(R.string.bot_owner_title);
        binding.myBotsToolbar.setNavigationOnClickListener(v -> {
            if (isAdded()) NavHostFragment.findNavController(this).navigateUp();
        });
        binding.myBotsList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.myBotsList.setItemAnimator(null);
        A11yContainerRules.suppressFocusTarget(binding.myBotsList);
        adapter = new BotOwnerListAdapter(this::openBot);
        binding.myBotsList.setAdapter(adapter);
        binding.myBotsEmptyState.setIcon(R.drawable.ic_smart_toy);
        binding.myBotsEmptyState.setTitle(getString(R.string.bot_owner_empty_heading));
        binding.myBotsEmptyState.setMessage(getString(R.string.bot_owner_empty_body));
        binding.myBotsRetryButton.setOnClickListener(v -> retryList());
        binding.myBotsLoadMoreButton.setOnClickListener(v -> {
            if (viewModel != null) viewModel.loadMore();
        });
        binding.myBotsCreateButton.setOnClickListener(v -> {
            if (viewModel == null || !isAdded()) return;
            if (!canCreate(viewModel.getCurrentState())) return;
            NavHostFragment.findNavController(this).navigate(R.id.action_myBots_to_botCreate);
        });
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        render(viewModel.getCurrentState());
    }

    @Override
    public void onResume() {
        super.onResume();
        if (viewModel != null) viewModel.onHostForeground();
    }

    private void openBot(@NonNull OwnerBotDto bot) {
        String botId = bot.getId();
        if (botId == null || botId.isBlank() || !isAdded()) return;
        Bundle args = new Bundle();
        args.putString(BotManageFragment.ARG_BOT_ID, botId);
        NavHostFragment.findNavController(this).navigate(R.id.botManageFragment, args);
    }

    private void retryList() {
        if (viewModel == null) return;
        MyBotsViewModel.State state = viewModel.getCurrentState();
        if (state.getBots().isEmpty() || state.getNextCursor() == null) {
            viewModel.refreshList();
        } else {
            viewModel.loadMore();
        }
    }

    private void render(@Nullable MyBotsViewModel.State state) {
        if (binding == null || viewModel == null || state == null) return;
        long epoch = state.getSessionEpoch();
        if (observedSessionEpoch != epoch) {
            observedSessionEpoch = epoch;
            initialListRequested = false;
            lastPendingMutation = state.getPendingMutation();
            lastCreateUncertain = state.isCreateUncertain();
        }
        refreshAfterCreateCompletion(state);
        List<OwnerBotDto> bots = state.getBots();
        boolean loading = state.isLoadingList() || state.isLoadingMore();
        boolean hasError = state.getListError() != null;
        boolean empty = bots.isEmpty() && !loading && !hasError;

        binding.myBotsLoadingRow.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.myBotsErrorContainer.setVisibility(hasError ? View.VISIBLE : View.GONE);
        binding.myBotsRetryButton.setEnabled(!loading);
        binding.myBotsRetryButton.setText(state.getNextCursor() != null && !bots.isEmpty()
                ? R.string.bot_discovery_retry_load_more : R.string.bot_delivery_retry);
        binding.myBotsEmptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.myBotsList.setVisibility(bots.isEmpty() ? View.GONE : View.VISIBLE);
        binding.myBotsLoadMoreButton.setVisibility(
                !loading && !hasError && !bots.isEmpty() && state.getNextCursor() != null
                        ? View.VISIBLE : View.GONE);
        binding.myBotsLoadMoreButton.setEnabled(!loading);
        binding.myBotsCreateButton.setEnabled(canCreate(state));
        adapter.submitBots(bots);

        if (state.isSessionActive() && !initialListRequested) {
            if (state.isLoadingList() || state.isLoadingMore() || !bots.isEmpty()
                    || state.getListError() != null || state.getPendingMutation() != null) {
                initialListRequested = true;
            } else {
                initialListRequested = true;
                viewModel.refreshList();
            }
        }
    }

    /**
     * Current admission for opening the create sheet: active session, no
     * pending mutation and no unresolved uncertain create. Initial list loading
     * also keeps mutations closed.
     */
    private static boolean canCreate(@Nullable MyBotsViewModel.State state) {
        return state != null && state.isSessionActive()
                && state.getPendingMutation() == null
                && !state.isCreateUncertain()
                && !state.isLoadingList()
                && !state.isLoadingMore();
    }

    /**
     * Refreshes the authoritative list after a create operation succeeds or an
     * uncertain create is reconciled from the confirmed list. The mutation is
     * never retried here; only a read is issued.
     */
    private void refreshAfterCreateCompletion(@NonNull MyBotsViewModel.State state) {
        Mutation pending = state.getPendingMutation();
        boolean refresh = false;
        if (lastPendingMutation == Mutation.CREATE && pending != Mutation.CREATE
                && state.getMutationError() == null && !state.isCreateUncertain()) {
            refresh = true;
        }
        if (lastCreateUncertain && !state.isCreateUncertain() && state.isSessionActive()) {
            refresh = true;
        }
        lastPendingMutation = pending;
        lastCreateUncertain = state.isCreateUncertain();
        if (refresh) viewModel.refreshList();
    }

    @Override
    public void onDestroyView() {
        if (binding != null) {
            binding.myBotsList.setAdapter(null);
        }
        if (adapter != null) adapter.submitBots(List.of());
        adapter = null;
        binding = null;
        viewModel = null;
        super.onDestroyView();
    }
}
