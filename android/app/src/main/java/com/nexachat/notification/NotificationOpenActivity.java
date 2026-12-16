package com.nexachat.notification;

import android.content.Intent;
import android.os.Bundle;
import androidx.activity.ComponentActivity;
import androidx.annotation.Nullable;
import com.nexachat.core.ui.InternalLaunchHandoff;
import com.nexachat.MainActivity;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;

/** Revalidates account, session and conversation membership before following a notification link. */
@AndroidEntryPoint
public final class NotificationOpenActivity extends ComponentActivity {
    @Inject NotificationAdmission admission;
    @Nullable private Disposable validation;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NotificationWorkRequest request = NotificationWorkRequest.fromIntent(getIntent());
        if (request == null) {
            finish();
            return;
        }
        validation = admission.syncAndCheck(request.getRecipientId(),
                        request.getSessionEpoch(), request.getConversationId())
                .flatMap(allowed -> allowed
                        ? Single.fromCallable(() -> admission.runIfCurrent(
                                request.getRecipientId(), request.getSessionEpoch(),
                                request.getConversationId(), conversation -> open(request,
                                        "GROUP".equalsIgnoreCase(conversation.getType()))))
                        : Single.just(false))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(opened -> {
                    if (!Boolean.TRUE.equals(opened)
                            && NotificationWorkRequest.TYPE_SHORTCUT.equals(request.getType())) {
                        openMainOnStaleShortcut();
                    }
                    finish();
                }, ignored -> {
                    if (NotificationWorkRequest.TYPE_SHORTCUT.equals(request.getType())) {
                        openMainOnStaleShortcut();
                    }
                    finish();
                });
    }

    /**
     * A stale launcher shortcut (logged out, rotated session, lost membership)
     * still lands the user in the app; notification links stay silent.
     */
    private void openMainOnStaleShortcut() {
        startActivity(mainIntent());
    }

    private Intent mainIntent() {
        return new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override
    protected void onDestroy() {
        if (validation != null) validation.dispose();
        super.onDestroy();
    }

    private void open(NotificationWorkRequest request, boolean isGroup) {
        var target = new InternalLaunchHandoff.NotificationTarget(request.getConversationId(),
                request.getSessionEpoch(), NotificationWorkRequest.TYPE_REMINDER.equals(request.getType()), isGroup);
        startActivity(mainIntent().putExtra(InternalLaunchHandoff.EXTRA_NONCE,
                InternalLaunchHandoff.prepareNotification(target)));
    }
}
