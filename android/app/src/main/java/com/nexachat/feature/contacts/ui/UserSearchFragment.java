package com.nexachat.feature.contacts.ui;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.support.Contact;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.databinding.FragmentUserSearchBinding;
import com.nexachat.feature.contacts.adapter.ConversationSearchAdapter;
import com.nexachat.feature.contacts.adapter.UserSearchAdapter;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import com.nexachat.feature.contacts.model.ContactErrorIds;
import com.nexachat.feature.contacts.model.ContactQueryFilter;
import com.nexachat.feature.contacts.viewmodel.ContactsViewModel;
/** Unified search across existing conversations/groups, contacts, and global user discovery (R4). */
@AndroidEntryPoint
public final class UserSearchFragment extends Fragment {

    @Inject public TokenStore tokenStore;
    private final com.nexachat.core.common.ViewDialogTracker dialogs =
            new com.nexachat.core.common.ViewDialogTracker();

    private FragmentUserSearchBinding binding;
    private ContactsViewModel viewModel;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final SerialDisposable qrSessionDisposable = new SerialDisposable();
    private UserSearchAdapter adapter;
    private ConversationSearchAdapter conversationAdapter;
    private List<ConversationSummary> currentConversationMatches = List.of();
    private boolean rendering;
    @Nullable private ContactDetailBinder detailBinder;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentUserSearchBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(ContactsViewModel.class);
        detailBinder = new ContactDetailBinder(this, viewModel);
        binding.toolbar.setTitle(R.string.action_search);
        binding.messageSearchButton.setOnClickListener(v -> chooseMessageScope());
        conversationAdapter = new ConversationSearchAdapter(conversation -> {
            Bundle args = new Bundle();
            args.putString("conversationId", conversation.getId());
            com.nexachat.core.common.SafeNavigation.navigateIfAt(
                    this, R.id.searchFragment, R.id.chatFragment, args);
        });
        binding.conversationResultsList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.conversationResultsList.setAdapter(conversationAdapter);
        adapter = new UserSearchAdapter(userId -> {
            ContactsViewModel.UiState ui = viewModel.getUiState().getValue();
            for (UserDto user : ui.getSearchResults()) {
                if (user.getId().equals(userId)) {
                    viewModel.openUserDetail(user);
                    return;
                }
            }
            for (Contact contact : ui.getContacts()) {
                if (contact.getUserId().equals(userId)) {
                    viewModel.openContactDetail(contact);
                    return;
                }
            }
        });
        binding.resultsList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.resultsList.setAdapter(adapter);
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.searchResultsScroll);
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.conversationResultsList);
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.resultsList);
        binding.toolbar.setNavigationOnClickListener(v -> NavHostFragment.findNavController(this).navigateUp());
        binding.scanQrButton.setOnClickListener(v -> {
            if (getChildFragmentManager().findFragmentByTag(QrFriendSheetFragment.TAG) == null
                    && isAdded() && !getChildFragmentManager().isStateSaved()) {
                QrFriendSheetFragment.newInstance(null, null, true)
                        .show(getChildFragmentManager(), QrFriendSheetFragment.TAG);
            }
        });
        binding.errorState.setOnRetry(viewModel::search);
        binding.emptyState.setTitle(getString(R.string.search_title));
        binding.emptyState.setMessage(getString(R.string.inbox_search_help));
        binding.emptyState.setIcon(R.drawable.ic_search_outline);
        binding.clearSearchButton.setOnClickListener(v -> binding.searchInput.setText(""));
        binding.searchSubmitButton.setOnClickListener(v -> viewModel.search());
        binding.searchInput.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                viewModel.search();
                return true;
            }
            return false;
        });
        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                binding.clearSearchButton.setVisibility(
                        s.length() > 0 ? View.VISIBLE : View.GONE);
                if (!rendering) {
                    viewModel.onQueryChange(s.toString());
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        rendering = true;
        binding.searchInput.setText(viewModel.getUiState().getValue().getQuery());
        rendering = false;
        viewModel.getMatchedConversations()
                .observe(getViewLifecycleOwner(), conversations -> {
                    currentConversationMatches = conversations == null ? List.of() : conversations;
                    conversationAdapter.submitList(currentConversationMatches);
                    ContactsViewModel.UiState current = viewModel.getUiState().getValue();
                    if (current != null) {
                        render(current);
                    }
                });
        viewModel.getUiState()
                .observe(getViewLifecycleOwner(), this::render);
        viewModel.getEvents()
                .observe(getViewLifecycleOwner(), event -> {
                    if (event instanceof ContactsViewModel.Event.OpenConversation open) {
                        Bundle args = new Bundle();
                        args.putString("conversationId", open.getConversationId());
                        com.nexachat.core.common.SafeNavigation.navigateIfAt(
                                this, R.id.searchFragment, R.id.chatFragment, args);
                    }
                });
        // UX-07: typing is the only action on this screen, so focus the field and raise
        // the IME once after the first layout/transition. Skipped on view recreation
        // (rotation / return from a chat) so the keyboard is never forced back open.
        if (state == null) {
            binding.searchInput.post(this::focusSearchOnOpen);
        }
    }

    private void focusSearchOnOpen() {
        if (binding == null || !isAdded() || getView() == null) {
            return;
        }
        binding.searchInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) requireContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        // Fragment arguments survive recreation while the credential check is
        // outstanding. Consume the link only after the UI accepts the handoff.
        String qrUserId = com.nexachat.feature.auth.service.AuthNav.validatedQrUserId(
                getArguments() == null ? null : getArguments().getString("qrUserId"));
        if (qrUserId != null) {
            // Deep links can arrive without a session; the QR sheet would fire contact
            // mutations, so only open it once a valid refresh credential is confirmed.
            openScannedUserSheetIfAuthenticated(qrUserId);
        }
    }

    private void openScannedUserSheetIfAuthenticated(@NonNull String qrUserId) {
        TokenStore store = tokenStore;
        if (store == null) {
            return;
        }
        qrSessionDisposable.set(store.getHasValidRefresh().first(false)
                .onErrorReturnItem(false)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(hasSession -> {
                    Bundle args = getArguments();
                    if (!isAdded() || !isResumed() || isStateSaved() || args == null) {
                        return;
                    }
                    if (!Boolean.TRUE.equals(hasSession)) {
                        if (getParentFragmentManager().isStateSaved()) {
                            return;
                        }
                        Bundle loginArgs = new Bundle();
                        loginArgs.putString(
                                com.nexachat.feature.auth.service.AuthNav.ARG_RETURN_QR_USER_ID, qrUserId);
                        if (com.nexachat.core.common.SafeNavigation.navigateIfAt(
                                this, R.id.searchFragment, R.id.action_global_login, loginArgs)) {
                            args.remove("qrUserId");
                        }
                        return;
                    }
                    if (getChildFragmentManager().findFragmentByTag(QrFriendSheetFragment.TAG) != null) {
                        args.remove("qrUserId");
                        return;
                    }
                    if (!getChildFragmentManager().isStateSaved()) {
                        QrFriendSheetFragment.forScannedUser(qrUserId)
                                .show(getChildFragmentManager(), QrFriendSheetFragment.TAG);
                        args.remove("qrUserId");
                    }
                }, ignored -> { }));
    }

    private void chooseMessageScope() {
        String query = binding.searchInput.getText().toString().trim();
        if (query.length() < com.nexachat.data.repository.MessageRepository.MIN_SEARCH_CHARS) return;
        List<ConversationSummary> rooms = viewModel.messageSearchScopes();
        if (rooms.isEmpty()) return;
        String[] names = new String[rooms.size()];
        for (int index = 0; index < rooms.size(); index++) {
            names[index] = com.nexachat.feature.inbox.adapter.ConversationPreviewHelper
                    .displayTitle(requireContext(), rooms.get(index));
        }
        dialogs.track(new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.inbox_pick_conversation)
                .setItems(names, (dialog, which) -> {
                    String room = rooms.get(which).getId();
                    if (viewModel.messageSearchScopes().stream().noneMatch(row -> room.equals(row.getId()))) return;
                    Bundle args = new Bundle();
                    args.putString("conversationId", room);
                    args.putString("initialSearchQuery", query);
                    com.nexachat.core.common.SafeNavigation.navigateIfAt(
                            this, R.id.searchFragment, R.id.chatFragment, args);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show());
    }

    private void render(@NonNull ContactsViewModel.UiState state) {
        if (binding == null) {
            return;
        }
        rendering = true;
        String query = state.getQuery();
        binding.messageSearchButton.setVisibility(
                query.trim().length() >= com.nexachat.data.repository.MessageRepository.MIN_SEARCH_CHARS
                        && viewModel.canSearchMessages() ? View.VISIBLE : View.GONE);
        if (!binding.searchInput.getText().toString().equals(query)) {
            binding.searchInput.setText(query);
        }
        rendering = false;

        List<UserDto> users = state.isSearched()
                ? state.getSearchResults()
                : java.util.Collections.emptyList();
        boolean showingSavedContacts = false;
        if (!state.isSearched() && users.isEmpty() && !state.getContacts().isEmpty()) {
            // Saved contacts are filtered locally while typing; the server
            // search only runs on explicit submit.
            List<Contact> matched = ContactQueryFilter.filter(
                    state.getContacts(), query.trim());
            if (!matched.isEmpty()) {
                showingSavedContacts = true;
                List<UserDto> contactUsers = new ArrayList<>(matched.size());
                for (Contact c : matched) {
                    contactUsers.add(new UserDto(
                            c.getUserId(),
                            c.getPhone(),
                            c.getPrimaryLabel(),
                            c.getAvatarUrl(),
                            c.getEmail(),
                            c.getEmailVerified()));
                }
                users = contactUsers;
            }
        }
        adapter.submitList(users);

        boolean showLoading = state.isLoading();
        ApiError error = state.getError();
        boolean showError = !showLoading && error != null;
        boolean hasConversations = !currentConversationMatches.isEmpty();
        boolean hasPeople = !users.isEmpty();
        boolean showEmpty = !showLoading && !showError && !hasConversations && !hasPeople;
        boolean showList = !showLoading && !showError && !users.isEmpty();
        boolean showConversations = !showLoading && !showError && hasConversations;

        binding.conversationsSectionHeader.setVisibility(showConversations ? View.VISIBLE : View.GONE);
        binding.conversationsSectionHeader.setText(query.isBlank()
                ? R.string.search_recent_conversations
                : R.string.search_section_conversations);
        binding.conversationResultsList.setVisibility(showConversations ? View.VISIBLE : View.GONE);
        binding.sectionHeader.setVisibility(showList ? View.VISIBLE : View.GONE);
        binding.sectionHeader.setText(showingSavedContacts
                ? R.string.contacts_title
                : R.string.search_section_people);
        binding.loadingState.setVisibility(showLoading ? View.VISIBLE : View.GONE);
        binding.resultsList.setVisibility(showList ? View.VISIBLE : View.GONE);
        binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        binding.errorState.setVisibility(showError ? View.VISIBLE : View.GONE);
        if (showEmpty) {
            if (state.isSearched()) {
                binding.emptyState.setTitle(getString(R.string.search_no_results));
                binding.emptyState.setMessage(getString(R.string.inbox_search_help));
            } else {
                binding.emptyState.setTitle(getString(R.string.search_title));
                binding.emptyState.setMessage(getString(R.string.inbox_search_help));
            }
        }
        if (showError && error != null) {
            binding.errorState.setMessage(getString(ContactErrorIds.messageId(error)));
        }

        if (detailBinder != null) {
            detailBinder.render(state);
        }
    }

    @Override
    public void onDestroyView() {
        dialogs.dismissAll();
        disposables.clear();
        qrSessionDisposable.set(null);
        if (detailBinder != null) {
            detailBinder.releaseForViewDestroy();
            detailBinder = null;
        }
        if (binding != null) {
            binding.conversationResultsList.setAdapter(null);
            binding.resultsList.setAdapter(null);
        }
        conversationAdapter = null;
        adapter = null;
        super.onDestroyView();
        binding = null;
    }
}
