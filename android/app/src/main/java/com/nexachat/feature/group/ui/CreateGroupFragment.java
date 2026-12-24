package com.nexachat.feature.group.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.ui.policy.CreateGroupListRules;
import com.nexachat.databinding.FragmentCreateGroupBinding;
import com.nexachat.feature.group.adapter.SelectableContactAdapter;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.Objects;
import com.nexachat.feature.group.model.CreateGroupEvent;
import com.nexachat.feature.group.model.GroupErrorText;
import com.nexachat.feature.group.viewmodel.CreateGroupUiState;
import com.nexachat.feature.group.viewmodel.CreateGroupViewModel;
/** Create a group from selected contacts and open its chat. */
@AndroidEntryPoint
public final class CreateGroupFragment extends Fragment {

    private FragmentCreateGroupBinding binding;
    private CreateGroupViewModel viewModel;
    private SelectableContactAdapter memberAdapter;
    private boolean renderingTitle;
    @Nullable private ApiError lastSnackbarError;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentCreateGroupBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(CreateGroupViewModel.class);
        binding.toolbar.setTitle(R.string.group_create_title);
        memberAdapter = new SelectableContactAdapter(viewModel::toggleMember);
        binding.memberPickerList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.memberPickerList.setAdapter(memberAdapter);
        binding.toolbar.setNavigationOnClickListener(v -> NavHostFragment.findNavController(this).navigateUp());
        binding.errorState.setOnRetry(viewModel::loadContacts);
        binding.emptyState.setAction(R.string.search_title, () ->
                com.nexachat.core.common.SafeNavigation.navigateIfAt(
                        this, R.id.groupCreateFragment, R.id.searchFragment));
        int minimum = CreateGroupUiState.MIN_SELECTED_MEMBERS;
        binding.membersHeader.setTitle(getResources().getQuantityString(
                R.plurals.group_members_minimum, minimum, minimum, minimum + 1));
        binding.emptyState.setTitle(getString(R.string.contacts_empty));
        binding.emptyState.setMessage(getString(R.string.contacts_empty_hint));
        binding.emptyState.setIcon(R.drawable.ic_person_outline);
        binding.groupNameLayout.setErrorAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        binding.groupNameInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (!renderingTitle) {
                    viewModel.onTitleChange(s.toString());
                }
            }
            @Override public void afterTextChanged(Editable e) {}
        });
        binding.createButton.setOnClickListener(v -> viewModel.create());
        viewModel.getUiState()
                .observe(getViewLifecycleOwner(), this::render);
        viewModel.getEvents()
                .observe(getViewLifecycleOwner(), raw -> {
                    CreateGroupEvent event = raw == null ? null : raw.consume();
                    if (event instanceof CreateGroupEvent.Created created) {
                        Bundle args = new Bundle();
                        args.putString("conversationId", created.getConversationId());
                        NavOptions options = new NavOptions.Builder()
                                .setPopUpTo(R.id.groupCreateFragment, true)
                                .build();
                        NavHostFragment.findNavController(this).navigate(R.id.chatFragment, args, options);
                    }
                });
    }

    private void render(@NonNull CreateGroupUiState state) {
        if (binding == null) {
            return;
        }
        renderingTitle = true;
        if (!binding.groupNameInput.getText().toString().equals(state.getTitle())) {
            binding.groupNameInput.setText(state.getTitle());
        }
        renderingTitle = false;
        int maxTitleLength = CreateGroupUiState.MAX_TITLE_LENGTH;
        String titleError = state.isTitleTooLong()
                ? getResources().getQuantityString(R.plurals.group_name_too_long, maxTitleLength, maxTitleLength)
                : null;
        if (!Objects.equals(binding.groupNameLayout.getError(), titleError)) {
            binding.groupNameLayout.setError(titleError);
        }

        memberAdapter.submit(state.getContacts(), state.getSelectedIds());
        boolean creating = state.isCreating();
        binding.groupNameLayout.setEnabled(!creating);
        memberAdapter.setSelectionEnabled(!creating);
        binding.createButton.setEnabled(state.isCanCreate());
        int selectedCount = state.getSelectedIds().size();
        String action = creating ? getString(R.string.group_create_progress)
                : getResources().getQuantityString(R.plurals.group_create_selection, selectedCount, selectedCount);
        if (!Objects.equals(binding.createButton.getText(), action)) {
            binding.createButton.setText(action);
        }

        boolean showLoadError = CreateGroupListRules.showLoadError(
                state.isLoading(), state.getContacts().isEmpty(), state.getError() != null);
        boolean showLoading = state.isLoading() && !state.isContactsLoaded();
        boolean showEmpty = !showLoading && !showLoadError && state.getContacts().isEmpty();
        boolean showPicker = !state.getContacts().isEmpty();

        binding.loadingState.setVisibility(showLoading ? View.VISIBLE : View.GONE);
        binding.groupForm.setVisibility(showPicker ? View.VISIBLE : View.GONE);
        binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        binding.errorState.setVisibility(showLoadError ? View.VISIBLE : View.GONE);
        if (showLoadError) {
            ApiError err = state.getError();
            binding.errorState.setMessage(getString(
                    err == null ? R.string.error_generic : GroupErrorText.resource(err)));
        }

        ApiError toastError = state.getError();
        if (toastError != null && !showLoadError && !Objects.equals(toastError, lastSnackbarError)) {
            lastSnackbarError = toastError;
            ApiError shownError = toastError;
            Snackbar.make(binding.getRoot(), getString(GroupErrorText.resource(shownError)), Snackbar.LENGTH_SHORT)
                    .addCallback(new Snackbar.Callback() {
                        @Override public void onDismissed(Snackbar transientBottomBar, int event) {
                            CreateGroupUiState current = viewModel.getUiState().getValue();
                            if (current != null && Objects.equals(current.getError(), shownError)) {
                                viewModel.dismissError();
                            }
                        }
                    })
                    .show();
        } else if (toastError == null) {
            lastSnackbarError = null;
        }
    }

    @Override
    public void onDestroyView() {
        if (binding != null) {
            binding.memberPickerList.setAdapter(null);
        }
        memberAdapter = null;
        super.onDestroyView();
        binding = null;
    }
}

