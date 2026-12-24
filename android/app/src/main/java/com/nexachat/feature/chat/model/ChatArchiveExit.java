package com.nexachat.feature.chat.model;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.Result;
import com.nexachat.core.ui.support.SnackbarDurations;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.feature.auth.model.ApiErrorText;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.CancellationException;
/** Archive feedback outlives the popped chat. Only the activity view, id and repository are captured. */
public final class ChatArchiveExit {
    private ChatArchiveExit() { }

    public static boolean leave(Fragment fragment, ConversationRepository repo, String archivedId) {
        if (!fragment.isAdded()) {
            return false;
        }
        View hostView = fragment.requireActivity().findViewById(android.R.id.content);
        boolean popped;
        try {
            popped = NavHostFragment.findNavController(fragment).popBackStack();
        } catch (IllegalStateException noNav) {
            popped = false;
        }
        if (!popped) {
            return false;
        }
        hostView.post(() -> showArchivedUndoSnackbar(hostView, repo, archivedId, 0));
        return true;
    }

    /** Waits up to two layout frames so InboxFragment attaches createGroupFab before anchoring. */
    private static void showArchivedUndoSnackbar(
            @NonNull View hostView,
            @NonNull ConversationRepository repo,
            @NonNull String archivedId,
            int attempt) {
        if (!hostView.isAttachedToWindow()) {
            return;
        }
        View root = hostView.getRootView();
        View inboxFab = root.findViewById(R.id.createGroupFab);
        if (inboxFab == null && attempt < 2) {
            hostView.post(() -> showArchivedUndoSnackbar(
                    hostView, repo, archivedId, attempt + 1));
            return;
        }
        Snackbar bar = Snackbar.make(
                hostView, R.string.conversation_archived_snackbar, Snackbar.LENGTH_LONG);
        if (inboxFab != null) {
            bar.setAnchorView(inboxFab);
        }
        bar.setDuration(SnackbarDurations.UNDO_MS);
        bar.setAction(R.string.action_undo, ignored -> {
            @SuppressWarnings("unused")
            io.reactivex.rxjava3.disposables.Disposable sub = repo
                    .setConversationArchived(archivedId, false)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(
                            result -> {
                                if (result instanceof Result.Failure<?> failure) {
                                    showUndoArchiveFailure(hostView,
                                            ApiErrorText.text(hostView.getContext(), failure.getError()));
                                }
                            },
                            error -> {
                                if (!(error instanceof CancellationException)) {
                                    showUndoArchiveFailure(hostView,
                                            hostView.getContext().getString(R.string.error_network));
                                }
                            });
        }).show();
    }

    private static void showUndoArchiveFailure(
            @NonNull View hostView, @NonNull CharSequence message) {
        if (!hostView.isAttachedToWindow()) {
            return;
        }
        Snackbar failBar = Snackbar.make(hostView, message, Snackbar.LENGTH_SHORT);
        View anchor = hostView.getRootView().findViewById(R.id.createGroupFab);
        if (anchor != null) {
            failBar.setAnchorView(anchor);
        }
        failBar.show();
    }

}
