package com.nexachat.notification.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.network.client.SettingsRepositoryEntryPoint;
import com.nexachat.core.ui.support.ThemeMapper;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.feature.chat.ui.ChatFragment;
import dagger.hilt.android.AndroidEntryPoint;
import dagger.hilt.android.EntryPointAccessors;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationWorkRequest;
/**
 * Embedded conversation activity for Android Chat Bubbles (API 30–36), enforcing session
 * membership admission, predictive back handling, and edge-to-edge system-bar + IME insets.
 */
@AndroidEntryPoint
public final class ChatBubbleActivity extends AppCompatActivity {

    @Inject public NotificationAdmission admission;
    @Nullable private Disposable admissionDisposable;
    /**
     * Conversation whose admitted mount had to wait because state was saved
     * while the async check was in flight; replayed on the next start/resume.
     */
    @Nullable private String pendingConversationId;

    /**
     * The bubble runs in its own task with the system locale, so the stored app
     * language has to be re-applied here or every bubble string falls back to
     * the device language.
     */
    @Override
    protected void attachBaseContext(@Nullable Context newBase) {
        super.attachBaseContext(newBase == null ? null : AppLocaleManager.wrapContext(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        SettingsRepository settings = EntryPointAccessors.fromApplication(
                        getApplicationContext(), SettingsRepositoryEntryPoint.class)
                .settingsRepository();
        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean night = nightMode == Configuration.UI_MODE_NIGHT_YES;
        com.nexachat.core.ui.theme.AppPalette.apply(this, settings.currentAppColor());
        if (ThemeMapper.shouldApplyAmoledBlack(
                settings.isAmoledBlack(), settings.currentThemeMode(), night)) {
            getTheme().applyStyle(R.style.ThemeOverlay_NexaChat_AmoledBlack, true);
        }
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_chat_bubble);

        View root = findViewById(R.id.bubbleFragmentContainer);
        if (root != null) {
            ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
                Insets insets = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
                view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                finish();
            }
        });

        NotificationWorkRequest request = NotificationWorkRequest.fromIntent(getIntent());
        if (request == null) {
            finish();
            return;
        }
        if (savedInstanceState != null
                && getSupportFragmentManager().findFragmentById(R.id.bubbleFragmentContainer) != null) {
            return;
        }
        admissionDisposable = admission.syncAndCheck(
                        request.getRecipientId(),
                        request.getSessionEpoch(),
                        request.getConversationId())
                .flatMap(allowed -> allowed
                        ? Single.fromCallable(() -> admission.runIfCurrent(
                                request.getRecipientId(),
                                request.getSessionEpoch(),
                                request.getConversationId(),
                                // No side effect runs inside the session/Room
                                // locks: the transaction only proves membership.
                                conversation -> { }))
                        : Single.just(false))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(admitted -> {
                    // The FragmentTransaction happens here, on the main thread and
                    // outside every admission lock.
                    if (Boolean.TRUE.equals(admitted)) {
                        if (!mountChat(request.getConversationId())
                                && !isFinishing() && !isDestroyed()) {
                            // State was saved while the check was in flight: keep the
                            // target and mount it when the bubble is started again.
                            pendingConversationId = request.getConversationId();
                        }
                    } else {
                        finish();
                    }
                }, ignored -> finish());
    }

    /**
     * @return true when the chat is mounted or already present; false when the
     * transaction is deferred because state is saved or the activity is leaving.
     */
    private boolean mountChat(@NonNull String conversationId) {
        if (isFinishing() || isDestroyed()) {
            return false;
        }
        if (getSupportFragmentManager().isStateSaved()) {
            return false;
        }
        if (getSupportFragmentManager().findFragmentById(R.id.bubbleFragmentContainer) == null) {
            getSupportFragmentManager()
                    .beginTransaction()
                    .replace(
                            R.id.bubbleFragmentContainer,
                            ChatFragment.newBubbleInstance(conversationId))
                    .commit();
        }
        pendingConversationId = null;
        return true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        retryPendingMount();
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        retryPendingMount();
    }

    private void retryPendingMount() {
        String pending = pendingConversationId;
        if (pending == null) {
            return;
        }
        if (isFinishing() || isDestroyed()) {
            pendingConversationId = null;
            return;
        }
        if (getSupportFragmentManager().isStateSaved()) {
            return;
        }
        pendingConversationId = null;
        if (!mountChat(pending) && !isFinishing() && !isDestroyed()) {
            pendingConversationId = pending;
        }
    }

    @Override
    protected void onDestroy() {
        pendingConversationId = null;
        if (admissionDisposable != null) {
            admissionDisposable.dispose();
        }
        super.onDestroy();
    }
}
