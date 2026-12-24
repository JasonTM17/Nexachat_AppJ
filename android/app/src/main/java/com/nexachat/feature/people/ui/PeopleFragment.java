package com.nexachat.feature.people.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.HorizontalScrollView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.databinding.FragmentPeopleBinding;
import com.nexachat.feature.contacts.ui.QrFriendSheetFragment;
import com.nexachat.feature.feed.ui.AuthorProfileSheetFragment;
import com.nexachat.feature.people.repository.FriendsRepository.Person;
import com.nexachat.feature.people.adapter.PeopleAdapter;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.List;
import com.nexachat.feature.people.model.PeopleSearch;
import com.nexachat.feature.people.model.PeopleTab;
import com.nexachat.feature.people.repository.FriendsRepository;
import com.nexachat.feature.people.viewmodel.PeopleViewModel;
/** Web-parity People/Friends overview: Suggestions, Requests, Sent and Friends. */
@AndroidEntryPoint
public final class PeopleFragment extends Fragment implements PeopleAdapter.Listener {

    public static final String ARG_START_TAB = "startTab";
    public static final String ARG_HIGHLIGHT_USER_ID = "highlightUserId";

    private FragmentPeopleBinding binding;
    private PeopleViewModel viewModel;
    private PeopleAdapter adapter;
    private boolean renderingTabs;
    private boolean renderingQuery;
    private final ViewDialogTracker dialogTracker = new ViewDialogTracker();
    private boolean hasResumed;
    private PeopleTab currentTab = PeopleTab.SUGGESTIONS;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = FragmentPeopleBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(this).get(PeopleViewModel.class);
        binding.peopleToolbar.setNavigationOnClickListener(
                ignored -> NavHostFragment.findNavController(this).navigateUp());
        binding.peopleToolbar.inflateMenu(R.menu.menu_people);
        binding.peopleToolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_people_info) {
                showInfoDialog();
                return true;
            }
            if (id == R.id.action_people_qr) {
                openQrScanner();
                return true;
            }
            return false;
        });
        adapter = new PeopleAdapter(this);
        LinearLayoutManager layoutManager = new LinearLayoutManager(requireContext());
        binding.peopleList.setLayoutManager(layoutManager);
        binding.peopleList.setAdapter(adapter);
        A11yContainerRules.suppressFocusTarget(binding.peopleList);
        A11yContainerRules.suppressFocusTarget(binding.peopleFilterScroll);
        binding.peopleLoading.setLabel(getString(R.string.people_loading));
        binding.peopleError.setOnRetry(viewModel::retry);
        binding.peopleRefresh.setOnRefreshListener(viewModel::refresh);
        binding.peopleFilterChips.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (renderingTabs || checkedIds.isEmpty()) {
                return;
            }
            PeopleTab tab = tabForChipId(checkedIds.get(0));
            if (tab != null) {
                viewModel.selectTab(tab);
            }
        });
        binding.peopleSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!renderingQuery) {
                    viewModel.setQuery(s == null ? "" : s.toString());
                }
            }

            @Override
            public void afterTextChanged(Editable s) { }
        });
        binding.peopleSearchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard();
                binding.peopleSearchInput.clearFocus();
                return true;
            }
            return false;
        });
        binding.peopleSearchClear.setOnClickListener(v -> binding.peopleSearchInput.setText(""));

        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getEvents().observe(getViewLifecycleOwner(), ignored -> handleEvent());
        getChildFragmentManager().setFragmentResultListener(
                AuthorProfileSheetFragment.RESULT_FRIEND_REQUESTED,
                getViewLifecycleOwner(),
                (requestKey, result) -> viewModel.refresh());

        Bundle args = getArguments();
        PeopleTab initialTab = PeopleTab.fromKey(
                args == null ? null : args.getString(ARG_START_TAB));
        String highlight = args == null ? null : args.getString(ARG_HIGHLIGHT_USER_ID);
        viewModel.start(initialTab, highlight);
        hasResumed = false;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (hasResumed) {
            viewModel.refresh();
        } else {
            hasResumed = true;
        }
    }

    private void handleEvent() {
        PeopleViewModel.Event event = viewModel.consumeEvent();
        if (event == null || binding == null) {
            return;
        }
        if (event instanceof PeopleViewModel.Event.Feedback feedback) {
            Snackbar.make(
                    binding.getRoot(),
                    feedback.messageRes(),
                    Snackbar.LENGTH_LONG).show();
        } else if (event instanceof PeopleViewModel.Event.OpenConversation open) {
            Bundle args = new Bundle();
            args.putString("conversationId", open.conversationId());
            SafeNavigation.navigateIfAt(this, R.id.peopleFragment, R.id.chatFragment, args);
        }
    }

    private void render(@NonNull PeopleViewModel.UiState state) {
        if (binding == null || adapter == null) {
            return;
        }
        renderFilters(state);
        renderSearch(state);
        renderStates(state);
        adapter.submit(state.visiblePeople(), state.getTab(), state.isBusy(),
                state.getHighlightedUserId());
        binding.peopleProgress.setVisibility(
                (state.isActing() || (state.isLoading() && state.isLoaded()))
                        ? View.VISIBLE : View.INVISIBLE);
        binding.peopleRefresh.setRefreshing(state.isRefreshing());
        binding.peopleRefresh.setEnabled(state.isLoaded() && !state.isBusy());
    }

    private void renderFilters(@NonNull PeopleViewModel.UiState state) {
        currentTab = state.getTab();
        int count = state.getIncoming().size();
        binding.peopleTabIncoming.setText(count > 0
                ? getString(R.string.people_tab_incoming_count, count)
                : getString(R.string.people_tab_incoming));
        int selectedId = chipIdFor(state.getTab());
        renderingTabs = true;
        Chip selected = binding.getRoot().findViewById(selectedId);
        if (selected != null) {
            selected.setChecked(true);
        }
        boolean enabled = state.isLoaded() && !state.isBusy();
        binding.peopleTabSuggestions.setEnabled(enabled);
        binding.peopleTabIncoming.setEnabled(enabled);
        binding.peopleTabOutgoing.setEnabled(enabled);
        binding.peopleTabFriends.setEnabled(enabled);
        renderingTabs = false;
        scrollSelectedFilterIntoView(selected);
    }

    /** Keep the active filter visible when the chip rail has to scroll in landscape. */
    private void scrollSelectedFilterIntoView(@Nullable View selectedChip) {
        if (binding == null || selectedChip == null) {
            return;
        }
        View railView = binding.getRoot().findViewById(R.id.peopleFilterRail);
        if (!(railView instanceof HorizontalScrollView rail)) {
            return;
        }
        int padding = getResources().getDimensionPixelSize(R.dimen.space_md);
        rail.post(() -> {
            if (binding == null || selectedChip.getWidth() == 0 || rail.getChildCount() == 0) {
                return;
            }
            int maxScroll = Math.max(0, rail.getChildAt(0).getWidth() - rail.getWidth());
            int target = Math.max(0, Math.min(selectedChip.getLeft() - padding, maxScroll));
            rail.smoothScrollTo(target, 0);
        });
    }

    private void renderSearch(@NonNull PeopleViewModel.UiState state) {
        boolean visible = state.isLoaded()
                && !state.isBusy()
                && !state.showsError()
                && !state.peopleForCurrentTab().isEmpty();
        binding.peopleSearchBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        String query = state.getQuery();
        if (!binding.peopleSearchInput.getText().toString().equals(query)) {
            renderingQuery = true;
            binding.peopleSearchInput.setText(query);
            renderingQuery = false;
        }
        binding.peopleSearchClear.setVisibility(
                visible && !query.isEmpty() ? View.VISIBLE : View.GONE);
        boolean showResults = visible && !PeopleSearch.fold(query).isEmpty();
        binding.peopleSearchResults.setVisibility(showResults ? View.VISIBLE : View.GONE);
        if (showResults) {
            int matches = state.visiblePeople().size();
            binding.peopleSearchResults.setText(matches == 0
                    ? getString(R.string.people_no_match)
                    : getResources().getQuantityString(
                            R.plurals.people_search_results, matches, matches));
        }
    }

    private void renderStates(@NonNull PeopleViewModel.UiState state) {
        boolean initialLoading = state.showsInitialLoading();
        boolean error = state.showsError();
        boolean contentVisible = !initialLoading && !error;
        binding.peopleLoading.setVisibility(initialLoading ? View.VISIBLE : View.GONE);
        binding.peopleError.setVisibility(error ? View.VISIBLE : View.GONE);
        if (error) {
            binding.peopleError.setMessage(getString(
                    state.getLoadFailure() == PeopleViewModel.LoadFailure.STALE
                            ? R.string.people_stale : R.string.people_error_load));
        }
        List<Person> raw = state.peopleForCurrentTab();
        boolean rawEmpty = raw.isEmpty();
        boolean showList = contentVisible && state.isLoaded() && !rawEmpty;
        boolean showEmpty = contentVisible && state.isLoaded() && rawEmpty;
        binding.peopleList.setVisibility(showList ? View.VISIBLE : View.GONE);
        binding.peopleEmpty.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        if (showEmpty) {
            PeopleTab tab = state.getTab();
            binding.peopleEmpty.setTitle(getString(emptyMessageRes(tab)));
            binding.peopleEmpty.setMessage(getString(emptyHintRes(tab)));
            binding.peopleEmpty.setIcon(R.drawable.ic_people);
            bindEmptyAction(state, tab);
        } else {
            binding.peopleEmpty.clearAction();
        }
    }

    /** Every empty tab offers the next useful step instead of a dead end. */
    private void bindEmptyAction(
            @NonNull PeopleViewModel.UiState state, @NonNull PeopleTab tab) {
        PeopleTab target = null;
        if (tab == PeopleTab.FRIENDS) {
            target = PeopleTab.SUGGESTIONS;
        } else if (tab != PeopleTab.INCOMING && !state.getIncoming().isEmpty()) {
            target = PeopleTab.INCOMING;
        } else if (tab != PeopleTab.SUGGESTIONS && !state.getSuggestions().isEmpty()) {
            target = PeopleTab.SUGGESTIONS;
        } else if (tab != PeopleTab.FRIENDS && !state.getFriends().isEmpty()) {
            target = PeopleTab.FRIENDS;
        }
        if (target != null) {
            final PeopleTab next = target;
            binding.peopleEmpty.setAction(nextTabLabel(next),
                    () -> viewModel.selectTab(next));
        } else if (tab == PeopleTab.SUGGESTIONS) {
            binding.peopleEmpty.setAction(R.string.people_refresh, viewModel::refresh);
        } else {
            binding.peopleEmpty.setAction(R.string.people_see_suggestions,
                    () -> viewModel.selectTab(PeopleTab.SUGGESTIONS));
        }
    }

    private void showInfoDialog() {
        if (!isAdded() || binding == null) {
            return;
        }
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.people_info_title)
                .setMessage(hintResFor(currentTab))
                .setPositiveButton(R.string.action_ok, null)
                .show());
    }

    private void openQrScanner() {
        if (!isAdded() || binding == null) {
            return;
        }
        FragmentManager fm = getChildFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag(QrFriendSheetFragment.TAG) != null) {
            return;
        }
        QrFriendSheetFragment.newInstance(null, null, true)
                .show(fm, QrFriendSheetFragment.TAG);
    }

    @Override
    public void onProfile(@NonNull Person person) {
        if (!isAdded() || binding == null) {
            return;
        }
        FragmentManager fm = getChildFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag(AuthorProfileSheetFragment.TAG) != null) {
            return;
        }
        AuthorProfileSheetFragment.newInstance(
                        person.userId(), person.displayName(), person.avatarUrl(),
                        false, false, true)
                .show(fm, AuthorProfileSheetFragment.TAG);
    }

    @Override
    public void onAction(@NonNull Person person, @NonNull FriendsRepository.Action action) {
        viewModel.performAction(person, action);
    }

    @Override
    public void onMessage(@NonNull Person person) {
        viewModel.messageFriend(person);
    }

    private int chipIdFor(PeopleTab tab) {
        return switch (tab) {
            case SUGGESTIONS -> R.id.peopleTabSuggestions;
            case INCOMING -> R.id.peopleTabIncoming;
            case OUTGOING -> R.id.peopleTabOutgoing;
            case FRIENDS -> R.id.peopleTabFriends;
        };
    }

    @Nullable
    private PeopleTab tabForChipId(int id) {
        if (id == R.id.peopleTabSuggestions) return PeopleTab.SUGGESTIONS;
        if (id == R.id.peopleTabIncoming) return PeopleTab.INCOMING;
        if (id == R.id.peopleTabOutgoing) return PeopleTab.OUTGOING;
        if (id == R.id.peopleTabFriends) return PeopleTab.FRIENDS;
        return null;
    }

    private static int emptyMessageRes(PeopleTab tab) {
        return switch (tab) {
            case SUGGESTIONS -> R.string.people_empty_suggestions;
            case INCOMING -> R.string.people_empty_incoming;
            case OUTGOING -> R.string.people_empty_outgoing;
            case FRIENDS -> R.string.people_empty_friends;
        };
    }

    private static int emptyHintRes(PeopleTab tab) {
        return switch (tab) {
            case SUGGESTIONS -> R.string.people_empty_suggestions_hint;
            case INCOMING -> R.string.people_empty_incoming_hint;
            case OUTGOING -> R.string.people_empty_outgoing_hint;
            case FRIENDS -> R.string.people_empty_friends_hint;
        };
    }

    private static int hintResFor(PeopleTab tab) {
        return switch (tab) {
            case SUGGESTIONS -> R.string.people_hint_suggestions;
            case INCOMING -> R.string.people_hint_incoming;
            case OUTGOING -> R.string.people_hint_outgoing;
            case FRIENDS -> R.string.people_hint_friends;
        };
    }

    private static int nextTabLabel(PeopleTab tab) {
        return switch (tab) {
            case SUGGESTIONS -> R.string.people_see_suggestions;
            case INCOMING -> R.string.people_see_incoming;
            case FRIENDS -> R.string.people_see_friends;
            case OUTGOING -> R.string.people_tab_outgoing;
        };
    }

    private void hideKeyboard() {
        View focused = binding == null ? null : binding.getRoot().findFocus();
        if (focused == null) {
            return;
        }
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) requireContext()
                        .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        }
    }

    @Override
    public void onDestroyView() {
        dialogTracker.dismissAll();
        if (binding != null) {
            binding.peopleList.setAdapter(null);
        }
        adapter = null;
        binding = null;
        super.onDestroyView();
    }
}
