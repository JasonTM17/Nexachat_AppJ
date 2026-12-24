package com.nexachat.feature.notices.ui;

import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.databinding.FragmentNoticesBinding;
import dagger.hilt.android.AndroidEntryPoint;
import com.nexachat.feature.notices.adapter.NoticeAdapter;
import com.nexachat.feature.notices.viewmodel.NoticesViewModel;
/** Staff moderation notices for the signed-in account, with read acknowledgement. */
@AndroidEntryPoint
public final class NoticesFragment extends Fragment {

    private FragmentNoticesBinding binding;
    private NoticesViewModel viewModel;
    private NoticeAdapter adapter;

    public NoticesFragment() {
        super(R.layout.fragment_notices);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding = FragmentNoticesBinding.bind(view);
        viewModel = new ViewModelProvider(this).get(NoticesViewModel.class);
        binding.noticesToolbar.setNavigationOnClickListener(
                ignored -> NavHostFragment.findNavController(this).navigateUp());
        adapter = new NoticeAdapter(viewModel::markRead);
        binding.noticesList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.noticesList.setAdapter(adapter);
        binding.noticesEmpty.setIcon(R.drawable.ic_warning);
        binding.noticesEmpty.setTitle(getString(R.string.notices_empty));
        binding.noticesEmpty.setMessage(getString(R.string.notices_empty_hint));
        binding.noticesError.setOnRetry(() -> viewModel.refresh());
        viewModel.getUiState().observe(getViewLifecycleOwner(), state -> {
            adapter.submit(state.getItems());
            binding.noticesProgress.setVisibility(
                    state.isLoading() ? View.VISIBLE : View.GONE);
            boolean showError = state.isError() && state.getItems().isEmpty();
            binding.noticesError.setVisibility(showError ? View.VISIBLE : View.GONE);
            if (showError) {
                binding.noticesError.setMessage(getString(R.string.notices_error));
            }
            binding.noticesEmpty.setVisibility(
                    !state.isLoading() && !state.isError() && state.getItems().isEmpty()
                            ? View.VISIBLE
                            : View.GONE);
            if (state.isError() && !state.getItems().isEmpty() && binding != null) {
                Snackbar.make(binding.getRoot(), R.string.notices_error,
                        Snackbar.LENGTH_SHORT).show();
                viewModel.consumeError();
            }
        });
        viewModel.getReadErrorEvent().observe(getViewLifecycleOwner(), noticeId -> {
            if (noticeId == null || binding == null) return;
            Snackbar.make(binding.getRoot(), R.string.notices_mark_read_failed,
                    Snackbar.LENGTH_SHORT).show();
            viewModel.consumeReadErrorEvent();
        });
    }

    @Override
    public void onDestroyView() {
        if (binding != null) {
            binding.noticesList.setAdapter(null);
            binding = null;
        }
        adapter = null;
        super.onDestroyView();
    }
}
