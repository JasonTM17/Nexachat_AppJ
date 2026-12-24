package com.nexachat.feature.profile.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import com.nexachat.R;
import com.nexachat.databinding.SheetProfileEditBinding;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import com.nexachat.feature.profile.viewmodel.ProfileViewModel;
/** Keep actions in one place. The parent owns both activity-result launchers. */
public final class ProfileEditSheet extends NexaBottomSheetFragment {
    public static final String TAG = "profile-edit";
    public static final String PICK_PHOTO = "profile-pick-photo";
    public static final String AVATAR = "avatar";

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.sheet_profile_edit, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applySheetInsets(view);
        SheetProfileEditBinding binding = SheetProfileEditBinding.bind(view);
        ProfileViewModel model = new ViewModelProvider(requireActivity()).get(ProfileViewModel.class);
        binding.editName.setOnClickListener(v -> {
            if (isAdded()) dismissAllowingStateLoss();
            model.startEditName();
        });
        binding.editBio.setOnClickListener(v -> {
            if (isAdded()) dismissAllowingStateLoss();
            model.startEditBio();
        });
        binding.editAvatar.setOnClickListener(v -> choosePhoto(true));
        binding.editCover.setOnClickListener(v -> choosePhoto(false));
        model.getUiState().observe(getViewLifecycleOwner(), state -> {
            var user = state.getUser();
            if (user == null) {
                if (isAdded()) dismissAllowingStateLoss();
                return;
            }
            boolean photoSaving = state.isPhotoSaving();
            binding.editAvatar.setEnabled(!photoSaving);
            binding.editCover.setEnabled(!photoSaving);
            binding.editCover.setText(state.isCoverSaving() ? R.string.profile_cover_saving
                    : user.getCoverUrl() != null ? R.string.profile_cover_change : R.string.profile_cover_add);
            String bio = user.getBio();
            binding.editBio.setText(bio == null || bio.isBlank()
                    ? R.string.profile_bio_empty : R.string.cd_edit_bio);
        });
    }

    private void choosePhoto(boolean avatar) {
        Bundle result = new Bundle();
        result.putBoolean(AVATAR, avatar);
        if (isAdded()) dismissAllowingStateLoss();
        getParentFragmentManager().setFragmentResult(PICK_PHOTO, result);
    }
}
