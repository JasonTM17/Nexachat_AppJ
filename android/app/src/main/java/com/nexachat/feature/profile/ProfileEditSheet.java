package com.nexachat.feature.profile;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;

import com.nexachat.R;
import com.nexachat.databinding.SheetProfileEditBinding;
import com.nexachat.feature.ui.NexaBottomSheetFragment;

/** Keep actions in one place. The parent owns both activity-result launchers. */
public final class ProfileEditSheet extends NexaBottomSheetFragment {
    static final String TAG = "profile-edit";
    static final String PICK_PHOTO = "profile-pick-photo";
    static final String AVATAR = "avatar";

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.sheet_profile_edit, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        SheetProfileEditBinding binding = SheetProfileEditBinding.bind(view);
        applySheetInsets(view);
        ProfileViewModel model = new ViewModelProvider(requireActivity()).get(ProfileViewModel.class);
        binding.editName.setOnClickListener(v -> {
            dismiss();
            model.startEditName();
        });
        binding.editBio.setOnClickListener(v -> {
            dismiss();
            model.startEditBio();
        });
        binding.editAvatar.setOnClickListener(v -> choosePhoto(true));
        binding.editCover.setOnClickListener(v -> choosePhoto(false));
        model.getUiState().observe(getViewLifecycleOwner(), state -> {
            var user = state.getUser();
            if (user == null) {
                dismissAllowingStateLoss();
                return;
            }
            boolean photoSaving = state.isPhotoSaving();
            binding.editAvatar.setEnabled(!photoSaving);
            binding.editCover.setEnabled(!photoSaving);
            binding.editCover.setText(state.isCoverSaving() ? R.string.profile_cover_saving
                    : user.getCoverUrl() != null ? R.string.profile_cover_change : R.string.profile_cover_add);
            binding.editBio.setText(user.getBio() == null ? R.string.profile_bio_empty : R.string.cd_edit_bio);
        });
    }

    private void choosePhoto(boolean avatar) {
        Bundle result = new Bundle();
        result.putBoolean(AVATAR, avatar);
        dismiss();
        getParentFragmentManager().setFragmentResult(PICK_PHOTO, result);
    }
}
