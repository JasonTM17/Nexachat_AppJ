package com.nexachat.feature.chat.model;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import androidx.fragment.app.Fragment;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.databinding.FragmentChatBinding;
/** Routes feedback to the current view and its visible bottom control. */
public final class ChatFeedback {
    private final Fragment fragment;
    private FragmentChatBinding binding;

    public ChatFeedback(Fragment fragment, FragmentChatBinding binding) {
        this.fragment = fragment;
        this.binding = binding;
    }

    public void detach() {
        binding = null;
    }

    /** Anchored feedback for composer-scoped events (voice, attachment open). */
    public void showComposerSnackbar(int messageId) {
        if (binding == null || !fragment.isAdded()) {
            return;
        }
        anchoredSnackbar(binding.getRoot(), messageId, Snackbar.LENGTH_SHORT)
                .show();
    }

    /**
     * Anchors to the scroll-down FAB while it is shown and to the composer bar
     * otherwise, so the action row is never covered by the floating button.
     */
    public Snackbar anchoredSnackbar(View host, int messageId, int length) {
        return anchoredSnackbar(host, fragment.getString(messageId), length);
    }

    public Snackbar anchoredSnackbar(View host, CharSequence message, int length) {
        Snackbar bar = Snackbar.make(host, message, length);
        if (binding.scrollDownFab.getVisibility() == View.VISIBLE) {
            bar.setAnchorView(binding.scrollDownFab);
        } else {
            bar.setAnchorView(binding.composerBar.getRoot());
        }
        return bar;
    }

    public void openAppSettings() {
        try {
            fragment.startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + fragment.requireContext().getPackageName())));
        } catch (ActivityNotFoundException ignored) {
            // No system handler; the snackbar already explained the requirement.
        }
    }
}
