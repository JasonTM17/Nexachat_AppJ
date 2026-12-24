package com.nexachat.feature.chat.service;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.chat.adapter.ChatActionImageButton;
import com.nexachat.feature.chat.voice.service.VoiceRecorder;
import java.io.File;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import com.nexachat.feature.chat.model.ChatFeedback;
import com.nexachat.feature.chat.model.VoiceRecordPermissionHelper;
import com.nexachat.feature.chat.model.VoiceStartCompletionRules;
import com.nexachat.feature.chat.model.VoiceTapFeedbackRules;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** View-scoped gestures, permission feedback and recording HUD. The ViewModel owns capture. */
public final class ChatVoiceController {
    private static final String PREFS_VOICE_PERMISSION = "chat_voice_permission";
    private static final String KEY_RECORD_AUDIO_REQUESTED = "record_audio_requested";
    private final Fragment fragment;
    private final ChatViewModel viewModel;
    private final ChatFeedback feedback;
    private final ViewDialogTracker dialogTracker;
    private final ActivityResultLauncher<String> recordAudioPermissionLauncher;
    private final BooleanSupplier encrypted;
    private final Runnable restoreShortcuts;
    private FragmentChatBinding binding;
    private VoiceRecorder voiceRecorder;
    private final Handler recordingHandler = new Handler(Looper.getMainLooper());
    private Runnable recordingTimerRunnable;
    private float recordStartX;
    private boolean recordingCancelled;
    private boolean accessibleVoiceRecordingActive;
    private boolean voiceStartPending;
    private boolean voiceStopWhenStarted;
    private boolean voiceSendWhenStarted;
    private long voiceStartGeneration;

    public ChatVoiceController(Fragment fragment, FragmentChatBinding binding, ChatViewModel viewModel,
            ChatFeedback feedback, ViewDialogTracker dialogTracker,
            ActivityResultLauncher<String> recordAudioPermissionLauncher,
            BooleanSupplier encrypted, Runnable restoreShortcuts) {
        this.fragment = fragment;
        this.binding = binding;
        this.viewModel = viewModel;
        this.feedback = feedback;
        this.dialogTracker = dialogTracker;
        this.recordAudioPermissionLauncher = recordAudioPermissionLauncher;
        this.encrypted = encrypted;
        this.restoreShortcuts = restoreShortcuts;
    }

    public void onPermissionResult(Boolean isGranted) {
        if (binding == null) return;
        boolean granted = Boolean.TRUE.equals(isGranted);
        boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                fragment.requireActivity(), Manifest.permission.RECORD_AUDIO);
        VoiceRecordPermissionHelper.ResultAction action =
                VoiceRecordPermissionHelper.permissionResultAction(
                        granted, rationale, recordAudioPermissionRequested());
        if (action == VoiceRecordPermissionHelper.ResultAction.NONE) {
            if (!VoiceRecordPermissionHelper.shouldBeginRecordingAfterPermissionGrant()) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.voice_too_short,
                        Snackbar.LENGTH_SHORT).show();
            }
            return;
        }
        showVoicePermissionSnackbar(
                action == VoiceRecordPermissionHelper.ResultAction.PERMANENT_DENIAL_SNACKBAR);
    }

    @SuppressLint("ClickableViewAccessibility")
    public void bind() {
        voiceRecorder = viewModel.getOrCreateVoiceRecorder(fragment.requireContext());
        ChatActionImageButton micButton = binding.composerBar.micButton;
        micButton.setOnClickListener(v -> handleAccessibleMicClick());
        micButton.setOnTouchListener((v, event) -> {
            if (binding == null) return false;
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    if (encrypted.getAsBoolean()) {
                        e2eeMediaUnsupported();
                        return true;
                    }
                    if (!ensureRecordAudioPermission()) {
                        return false;
                    }
                    recordStartX = event.getRawX();
                    recordingCancelled = false;
                    accessibleVoiceRecordingActive = false;
                    resetAccessibleVoiceRecordingUi();
                    if (!beginVoiceRecording(v)) {
                        // Consume the tap so it cannot fall through to the accessible
                        // click path and retry silently; the hint explains the gesture.
                        showQuickTapHint();
                        return true;
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    // voiceStartPending first: isRecording() is synchronized
                    // on the recorder and would block while start() runs.
                    if (voiceRecorder == null || (!voiceStartPending && !voiceRecorder.isRecording())) {
                        return false;
                    }
                    float deltaX = recordStartX - event.getRawX();
                    float thresholdPx = 80 * fragment.getResources().getDisplayMetrics().density;
                    if (deltaX > thresholdPx) {
                        if (!recordingCancelled) {
                            recordingCancelled = true;
                            binding.composerBar.recordingCancelLabel.setText(R.string.voice_release_to_cancel);
                            binding.composerBar.recordingCancelLabel.setTextColor(
                                    ContextCompat.getColor(fragment.requireContext(), R.color.error_red));
                        }
                    } else {
                        if (recordingCancelled) {
                            recordingCancelled = false;
                            binding.composerBar.recordingCancelLabel.setText(R.string.voice_slide_to_cancel);
                            binding.composerBar.recordingCancelLabel.setTextColor(
                                    ContextCompat.getColor(fragment.requireContext(), R.color.text_secondary_light));
                        }
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    if (voiceStartPending) {
                        voiceStopWhenStarted = true;
                        if (!recordingCancelled) {
                            // A plain release inside the start window matches the
                            // old too-short path: still cancelled, hint intact.
                            feedback.showComposerSnackbar(R.string.voice_too_short);
                        }
                        recordingCancelled = true;
                        return true;
                    }
                    finishVoiceRecording(recordingCancelled, false);
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    if (!v.isAttachedToWindow()
                            || (fragment.getActivity() != null
                                    && fragment.getActivity().isChangingConfigurations())) {
                        // Teardown cancels the held touch before the view dies;
                        // keep the ViewModel-owned capture running so the new
                        // view reattaches the HUD in tap-controlled mode.
                        viewModel.setVoiceRetainedForConfigChange(true);
                        return true;
                    }
                    if (voiceStartPending) {
                        voiceStopWhenStarted = true;
                        return true;
                    }
                    finishVoiceRecording(true, false);
                    return true;
            }
            return false;
        });
        if (viewModel.isVoiceRetainedForConfigChange()) {
            // The retained flag only releases once an active capture is
            // confirmed; a start still in-flight on the executor must keep it
            // so the completion runnable does not cancel the recording.
            maybeResumeVoiceRecording(micButton, 0);
        }
    }

    @Nullable private Runnable voiceResumePoll;

    private void maybeResumeVoiceRecording(@NonNull ChatActionImageButton micButton, int attempt) {
        voiceResumePoll = null;
        if (binding == null || !fragment.isAdded() || !viewModel.isVoiceRetainedForConfigChange()) {
            return;
        }
        if (viewModel.isVoiceRecordingActive()) {
            viewModel.setVoiceRetainedForConfigChange(false);
            resumeVoiceRecordingAfterConfigChange(micButton);
            return;
        }
        if (attempt < 10) {
            // start() can still be mid-prepare on the start executor.
            voiceResumePoll = () -> maybeResumeVoiceRecording(micButton, attempt + 1);
            recordingHandler.postDelayed(voiceResumePoll, 250);
        } else {
            // The recorder never came up; drop it instead of holding the mic.
            viewModel.setVoiceRetainedForConfigChange(false);
            viewModel.releaseVoiceRecorder();
            voiceRecorder = null;
        }
    }

    /**
     * The recorder survived view recreation; the held touch was cancelled by
     * the config change, so the HUD comes back in the tap-controlled
     * (accessible) mode: tap the mic to send, accessibility action cancels.
     */
    private void resumeVoiceRecordingAfterConfigChange(@NonNull ChatActionImageButton micButton) {
        voiceRecorder = viewModel.getVoiceRecorder();
        recordingCancelled = false;
        voiceStartPending = false;
        voiceStopWhenStarted = false;
        voiceSendWhenStarted = false;
        accessibleVoiceRecordingActive = true;
        showVoiceRecordingOverlay();
        binding.composerBar.recordingCancelLabel.setText(R.string.voice_recording_active_hint);
        binding.composerBar.recordingCancelLabel.setTextColor(
                ContextCompat.getColor(fragment.requireContext(), R.color.text_secondary_light));
        micButton.setAccessibleVoiceRecording(true,
                () -> finishVoiceRecording(true, true));
        scheduleRecordingTimer();
        announceVoiceRecordingState(R.string.cd_record_voice);
    }

    private void e2eeMediaUnsupported() {
        feedback.anchoredSnackbar(binding.getRoot(), R.string.e2ee_composer_unsupported,
                Snackbar.LENGTH_SHORT).show();
    }

    private void handleAccessibleMicClick() {
        if (encrypted.getAsBoolean()) {
            e2eeMediaUnsupported();
            return;
        }
        // voiceStartPending first: isRecording() is synchronized on the
        // recorder and would block while start() runs off the main thread.
        if (voiceRecorder != null && (voiceStartPending || voiceRecorder.isRecording())) {
            if (voiceStartPending) {
                voiceSendWhenStarted = true;
            } else {
                finishVoiceRecording(false, true);
            }
            announceVoiceRecordingState(R.string.cd_send);
            return;
        }
        if (!ensureRecordAudioPermission()) {
            return;
        }
        recordingCancelled = false;
        accessibleVoiceRecordingActive = true;
        if (!beginVoiceRecording(binding.composerBar.micButton)) {
            accessibleVoiceRecordingActive = false;
            resetAccessibleVoiceRecordingUi();
            return;
        }
        binding.composerBar.micButton.setAccessibleVoiceRecording(true, () -> {
            // voiceStartPending first: isRecording() is synchronized on the
            // recorder and would block while start() runs off the main thread.
            if (voiceStartPending) {
                voiceStopWhenStarted = true;
                announceVoiceRecordingState(R.string.voice_release_to_cancel);
                return;
            }
            if (voiceRecorder != null && voiceRecorder.isRecording()) {
                finishVoiceRecording(true, true);
                announceVoiceRecordingState(R.string.voice_release_to_cancel);
            }
        });
        announceVoiceRecordingState(R.string.cd_record_voice);
    }

    private boolean ensureRecordAudioPermission() {
        boolean granted = ContextCompat.checkSelfPermission(fragment.requireContext(), Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                fragment.requireActivity(), Manifest.permission.RECORD_AUDIO);
        VoiceRecordPermissionHelper.TapAction action = VoiceRecordPermissionHelper.tapAction(
                granted, rationale, recordAudioPermissionRequested());
        if (action == VoiceRecordPermissionHelper.TapAction.PROCEED) {
            return true;
        }
        if (action == VoiceRecordPermissionHelper.TapAction.SHOW_RATIONALE) {
            showMicRationaleThenRequest();
        } else if (action == VoiceRecordPermissionHelper.TapAction.REQUEST_PERMISSION) {
            launchRecordAudioRequest();
        } else if (action == VoiceRecordPermissionHelper.TapAction.OPEN_SETTINGS) {
            showVoicePermissionSnackbar(true);
        }
        return false;
    }

    private void launchRecordAudioRequest() {
        markRecordAudioRequested();
        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
    }

    private void showMicRationaleThenRequest() {
        dialogTracker.track(new MaterialAlertDialogBuilder(fragment.requireContext())
                .setMessage(R.string.voice_mic_rationale)
                .setPositiveButton(R.string.call_permission_continue,
                        (dialog, which) -> launchRecordAudioRequest())
                .setNegativeButton(R.string.call_permission_cancel, null)
                .show());
    }

    private void showVoicePermissionSnackbar(boolean offerSettings) {
        if (binding == null || !fragment.isAdded()) return;
        if (offerSettings) {
            // Permanent denial: a fading snackbar reads as a dead mic button, so
            // show a persistent dialog that routes to app settings instead.
            dialogTracker.track(new MaterialAlertDialogBuilder(fragment.requireContext())
                    .setMessage(R.string.voice_permission_required)
                    .setPositiveButton(R.string.action_open_app_settings,
                            (dialog, which) -> feedback.openAppSettings())
                    .setNegativeButton(R.string.action_cancel, null)
                    .show());
            return;
        }
        feedback.anchoredSnackbar(binding.getRoot(), R.string.voice_permission_required,
                Snackbar.LENGTH_LONG).show();
    }

    private boolean recordAudioPermissionRequested() {
        return fragment.requireContext().getSharedPreferences(PREFS_VOICE_PERMISSION, Context.MODE_PRIVATE)
                .getBoolean(KEY_RECORD_AUDIO_REQUESTED, false);
    }

    private void markRecordAudioRequested() {
        fragment.requireContext().getSharedPreferences(PREFS_VOICE_PERMISSION, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_RECORD_AUDIO_REQUESTED, true).apply();
    }

    private boolean beginVoiceRecording(@NonNull View source) {
        if (voiceRecorder == null) {
            voiceRecorder = viewModel.getOrCreateVoiceRecorder(fragment.requireContext());
        }
        // MediaRecorder prepare()/start() can block for seconds on slow
        // devices; run it off the main thread so ACTION_DOWN cannot ANR.
        if (voiceStartPending || voiceRecorder.isRecording()) {
            return false;
        }
        voiceStartPending = true;
        voiceStopWhenStarted = false;
        voiceSendWhenStarted = false;
        source.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        showVoiceRecordingOverlay();
        final VoiceRecorder recorder = voiceRecorder;
        final long startGeneration = ++voiceStartGeneration;
        voiceStartExecutor().execute(() -> {
            boolean started = recorder.start();
            recordingHandler.post(() -> {
                if (VoiceStartCompletionRules.isStale(startGeneration, voiceStartGeneration)) {
                    // A newer attempt or teardown owns the voice flags now;
                    // this completion's only job is to not leak the recorder.
                    if (started) {
                        recorder.cancel();
                    }
                    return;
                }
                voiceStartPending = false;
                if (binding == null) {
                    // View gone mid-start: cancel unless the recorder was
                    // retained for a configuration change; the next view
                    // re-attaches the HUD to the live capture.
                    if (started && !viewModel.isVoiceRetainedForConfigChange()) {
                        recorder.cancel();
                    }
                    return;
                }
                if (!started) {
                    restoreComposerAfterRecording();
                    resetAccessibleVoiceRecordingUi();
                    // The old synchronous failure surfaced the same hint; a
                    // silent return would just flash the recording overlay.
                    showQuickTapHint();
                    return;
                }
                scheduleRecordingTimer();
                if (voiceStopWhenStarted) {
                    finishVoiceRecording(true, false);
                } else if (voiceSendWhenStarted) {
                    finishVoiceRecording(false, true);
                }
            });
        });
        return true;
    }

    private void showQuickTapHint() {
        feedback.showComposerSnackbar(VoiceTapFeedbackRules.quickTapHintMessageId());
    }

    private ExecutorService voiceStartExecutor() {
        return viewModel.voiceStartExecutor();
    }

    private void showVoiceRecordingOverlay() {
        binding.composerBar.attachButton.setVisibility(View.GONE);
        binding.composerBar.cameraButton.setVisibility(View.GONE);
        binding.composerBar.stickerButton.setVisibility(View.GONE);
        binding.composerBar.messageInput.setVisibility(View.GONE);
        binding.composerBar.recordingOverlay.setVisibility(View.VISIBLE);
        binding.composerBar.recordingDuration.setText(R.string.voice_recording_duration_zero);
        binding.composerBar.recordingCancelLabel.setText(R.string.voice_slide_to_cancel);
        binding.composerBar.recordingCancelLabel.setTextColor(
                ContextCompat.getColor(fragment.requireContext(), R.color.text_secondary_light));
    }

    private void scheduleRecordingTimer() {
        recordingTimerRunnable = new Runnable() {
            @Override
            public void run() {
                if (voiceRecorder != null && voiceRecorder.isRecording()) {
                    long durationSec = voiceRecorder.getDurationMs() / 1000;
                    long minutes = durationSec / 60;
                    long seconds = durationSec % 60;
                    if (binding != null) {
                        binding.composerBar.recordingDuration.setText(
                                String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds));
                        binding.composerBar.recordingDot.setAlpha(
                                binding.composerBar.recordingDot.getAlpha() == 1f ? 0.3f : 1f);
                    }
                    recordingHandler.postDelayed(this, 500);
                }
            }
        };
        recordingHandler.postDelayed(recordingTimerRunnable, 500);
    }

    private void finishVoiceRecording(boolean cancel, boolean fromAccessibleControl) {
        if (recordingTimerRunnable != null) {
            recordingHandler.removeCallbacks(recordingTimerRunnable);
            recordingTimerRunnable = null;
        }
        restoreComposerAfterRecording();
        if (voiceRecorder == null) {
            resetAccessibleVoiceRecordingUi();
            return;
        }
        if (cancel) {
            voiceRecorder.cancel();
        } else if (VoiceTapFeedbackRules.finishWithoutRecordingIsQuiet(
                voiceRecorder.isRecording())) {
            resetAccessibleVoiceRecordingUi();
            return;
        } else {
            long durationMs = voiceRecorder.getDurationMs();
            File audioFile = voiceRecorder.stop();
            if (durationMs < 1000L || audioFile == null) {
                if (audioFile != null && audioFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    audioFile.delete();
                }
                feedback.showComposerSnackbar(R.string.voice_too_short);
            } else {
                Uri voiceUri = FileProvider.getUriForFile(
                        fragment.requireContext(),
                        fragment.requireContext().getPackageName() + ".fileprovider",
                        audioFile);
                viewModel.sendAttachments(Collections.singletonList(voiceUri), durationMs);
            }
        }
        if (fromAccessibleControl || accessibleVoiceRecordingActive) {
            resetAccessibleVoiceRecordingUi();
        }
    }

    private void resetAccessibleVoiceRecordingUi() {
        accessibleVoiceRecordingActive = false;
        if (binding != null) {
            binding.composerBar.micButton.setAccessibleVoiceRecording(false, null);
        }
    }

    private void announceVoiceRecordingState(int messageId) {
        if (binding == null) {
            return;
        }
        binding.composerBar.micButton.announceForAccessibility(fragment.getString(messageId));
    }

    private void restoreComposerAfterRecording() {
        if (binding == null) return;
        binding.composerBar.recordingOverlay.setVisibility(View.GONE);
        restoreShortcuts.run();
        binding.composerBar.messageInput.setVisibility(View.VISIBLE);
        binding.composerBar.recordingDot.setAlpha(1f);
    }

    /** Cancel any active or starting capture when the screen backgrounds (not rotation). */
    public void cancelForBackground() {
        if (voiceRecorder == null && !voiceStartPending && !viewModel.isVoiceRecordingActive()) {
            return;
        }
        if (voiceStartPending) {
            voiceStopWhenStarted = true;
            voiceSendWhenStarted = false;
            return;
        }
        if (voiceRecorder != null && (voiceRecorder.isRecording() || viewModel.isVoiceRecordingActive())) {
            finishVoiceRecording(true, true);
        }
    }

    public void detach(boolean configChange) {
        if (recordingTimerRunnable != null) {
            recordingHandler.removeCallbacks(recordingTimerRunnable);
        }
        if (voiceResumePoll != null) {
            recordingHandler.removeCallbacks(voiceResumePoll);
            voiceResumePoll = null;
        }
        if (voiceRecorder != null || viewModel.getVoiceRecorder() != null) {
            if (configChange) {
                // View is being recreated (rotation, font, theme); the recorder
                // and start executor live on the ViewModel and keep running.
                // Only a capture that is running or starting needs its HUD back;
                // an idle recorder just stays parked on the ViewModel.
                if (voiceStartPending || viewModel.isVoiceRecordingActive()) {
                    viewModel.setVoiceRetainedForConfigChange(true);
                }
            } else {
                viewModel.releaseVoiceRecorder();
            }
            voiceRecorder = null;
        }
        if (!configChange) {
            // Mark in-flight start completions stale so they cannot reattach
            // UI or leak state into a future view of this fragment.
            voiceStartGeneration++;
        }
        voiceStartPending = false;
        voiceStopWhenStarted = false;
        voiceSendWhenStarted = false;
        binding = null;
    }
}
