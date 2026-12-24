package com.nexachat.feature.chat.service;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.view.View;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
import com.nexachat.feature.chat.live.service.LiveLocationTracker;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.util.Map;
import java.util.function.Supplier;
import com.nexachat.feature.chat.model.ChatFeedback;
import com.nexachat.feature.chat.model.CurrentLocationFetcher;
import com.nexachat.feature.chat.model.ShareLocationPermissionHelper;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.ui.SharedContentSheet;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** Location permissions, encrypted picker routing, and the live-session banner for one chat view. */
public final class ChatLocationController {
    private static final String PREFS_LOCATION_PERMISSION = "chat_location_permission";
    private static final String KEY_LOCATION_REQUESTED = "location_requested";
    private final Fragment fragment;
    private final ChatViewModel viewModel;
    private final ChatFeedback feedback;
    private final ViewDialogTracker dialogTracker;
    private final ActivityResultLauncher<String[]> locationPermissionLauncher;
    private final LiveLocationSender liveLocationSender;
    private final LiveLocationTracker liveLocationTracker;
    private final String conversationId;
    private final Supplier<ChatViewModel.UiState> currentState;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private FragmentChatBinding binding;
    private boolean locationFetchInFlight;
    @Nullable private android.os.CancellationSignal locationFetchSignal;

    public ChatLocationController(Fragment fragment, FragmentChatBinding binding, ChatViewModel viewModel,
            ChatFeedback feedback, ViewDialogTracker dialogTracker,
            ActivityResultLauncher<String[]> locationPermissionLauncher,
            LiveLocationSender liveLocationSender, LiveLocationTracker liveLocationTracker,
            String conversationId, Supplier<ChatViewModel.UiState> currentState) {
        this.fragment = fragment;
        this.binding = binding;
        this.viewModel = viewModel;
        this.feedback = feedback;
        this.dialogTracker = dialogTracker;
        this.locationPermissionLauncher = locationPermissionLauncher;
        this.liveLocationSender = liveLocationSender;
        this.liveLocationTracker = liveLocationTracker;
        this.conversationId = conversationId;
        this.currentState = currentState;
    }

    public void onPermissionResult(Map<String, Boolean> grants) {
        if (binding == null) return;
        boolean granted = grants != null && grants.containsValue(Boolean.TRUE);
        ShareLocationPermissionHelper.ResultAction action =
                ShareLocationPermissionHelper.resultAction(
                        granted, locationRationaleShown(),
                        locationPermissionRequested());
        if (action == ShareLocationPermissionHelper.ResultAction.PROCEED) {
            beginLocationFetch();
            return;
        }
        showLocationPermissionSnackbar(
                action == ShareLocationPermissionHelper.ResultAction.PERMANENT_DENIAL);
    }

    private boolean ensureLocationPermission() {
        boolean granted = ContextCompat.checkSelfPermission(
                fragment.requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(
                        fragment.requireContext(), Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
        ShareLocationPermissionHelper.TapAction action =
                ShareLocationPermissionHelper.tapAction(
                        granted, locationRationaleShown(), locationPermissionRequested());
        if (action == ShareLocationPermissionHelper.TapAction.PROCEED) {
            return true;
        }
        if (action == ShareLocationPermissionHelper.TapAction.SHOW_RATIONALE) {
            showLocationRationaleThenRequest();
        } else if (action == ShareLocationPermissionHelper.TapAction.REQUEST_PERMISSION) {
            launchLocationRequest();
        } else if (action == ShareLocationPermissionHelper.TapAction.OPEN_SETTINGS) {
            showLocationPermissionSnackbar(true);
        }
        return false;
    }

    private boolean locationRationaleShown() {
        return ActivityCompat.shouldShowRequestPermissionRationale(
                fragment.requireActivity(), Manifest.permission.ACCESS_FINE_LOCATION)
                || ActivityCompat.shouldShowRequestPermissionRationale(
                        fragment.requireActivity(), Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    private void launchLocationRequest() {
        markLocationRequested();
        locationPermissionLauncher.launch(new String[] {
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION});
    }

    private void showLocationRationaleThenRequest() {
        dialogTracker.track(new MaterialAlertDialogBuilder(fragment.requireContext())
                .setMessage(R.string.location_permission_rationale)
                .setPositiveButton(R.string.call_permission_continue,
                        (dialog, which) -> launchLocationRequest())
                .setNegativeButton(R.string.call_permission_cancel, null)
                .show());
    }

    private void showLocationPermissionSnackbar(boolean offerSettings) {
        if (binding == null || !fragment.isAdded()) return;
        if (offerSettings) {
            // Permanent denial, same treatment as the mic flow: a dialog
            // routes to app settings instead of a fading snackbar.
            dialogTracker.track(new MaterialAlertDialogBuilder(fragment.requireContext())
                    .setMessage(R.string.location_permission_required)
                    .setPositiveButton(R.string.action_open_app_settings,
                            (dialog, which) -> feedback.openAppSettings())
                    .setNegativeButton(R.string.action_cancel, null)
                    .show());
            return;
        }
        feedback.anchoredSnackbar(binding.getRoot(), R.string.location_permission_required,
                Snackbar.LENGTH_LONG).show();
    }

    private void beginLocationFetch() {
        if (!fragment.isAdded() || locationFetchInFlight) return;
        locationFetchInFlight = true;
        if (locationFetchSignal != null) {
            locationFetchSignal.cancel();
        }
        locationFetchSignal = new android.os.CancellationSignal();
        android.os.CancellationSignal activeSignal = locationFetchSignal;
        if (binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.location_fetching, Snackbar.LENGTH_SHORT).show();
        }
        CurrentLocationFetcher.fetch(fragment.requireContext(), (location, status) -> {
            if (locationFetchSignal == activeSignal) {
                locationFetchInFlight = false;
                locationFetchSignal = null;
            }
            if (!fragment.isAdded() || binding == null || fragment.getChildFragmentManager().isStateSaved()) {
                return;
            }
            switch (status) {
                case OK -> {
                    if (location != null && fragment.getChildFragmentManager()
                            .findFragmentByTag(SharedContentSheet.TAG) == null) {
                        ChatViewModel.UiState state = currentState.get();
                        SharedContentSheet.forLocation(
                                        location.getLatitude(), location.getLongitude(),
                                        null, state != null && state.isE2eeEnabled())
                                .show(fragment.getChildFragmentManager(), SharedContentSheet.TAG);
                    }
                }
                case DISABLED -> feedback.anchoredSnackbar(binding.getRoot(),
                                R.string.location_disabled, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_open_app_settings,
                                v -> openLocationSettings())
                        .show();
                default -> feedback.anchoredSnackbar(binding.getRoot(),
                                R.string.location_unavailable, Snackbar.LENGTH_LONG)
                        .show();
            }
        }, activeSignal);
    }

    private void openLocationSettings() {
        try {
            fragment.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        } catch (ActivityNotFoundException ignored) {
            feedback.openAppSettings();
        }
    }

    private boolean locationPermissionRequested() {
        return fragment.requireContext().getSharedPreferences(PREFS_LOCATION_PERMISSION, Context.MODE_PRIVATE)
                .getBoolean(KEY_LOCATION_REQUESTED, false);
    }

    private void markLocationRequested() {
        fragment.requireContext().getSharedPreferences(PREFS_LOCATION_PERMISSION, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_LOCATION_REQUESTED, true).apply();
    }

    public void onPickLocation() {
        if (!ensureLocationPermission()) {
            return;
        }
        ChatViewModel.UiState state = currentState.get();
        if (state != null && state.isE2eeEnabled()) {
            // An E2EE coordinate must never reach OpenStreetMap; share the current
            // fix through the confirmation sheet without opening the tile map.
            beginLocationFetch();
            return;
        }
        // A map beats a bare "use my current position": the user can send any spot.
        if (fragment.isStateSaved() || fragment.getChildFragmentManager()
                .findFragmentByTag(com.nexachat.feature.chat.map.ui.LocationPickerDialog.TAG) != null) {
            beginLocationFetch();
            return;
        }
        com.nexachat.feature.chat.map.ui.LocationPickerDialog.newInstance(false)
                .show(fragment.getChildFragmentManager(),
                        com.nexachat.feature.chat.map.ui.LocationPickerDialog.TAG);
    }

    /** The picker chose a spot; the existing confirmation sheet owns the send. */
    public void onPlacePicked(
            double latitude, double longitude, @Nullable String label) {
        if (fragment.isStateSaved() || binding == null || fragment.getChildFragmentManager()
                .findFragmentByTag(SharedContentSheet.TAG) != null) {
            return;
        }
        ChatViewModel.UiState state = currentState.get();
        SharedContentSheet.forLocation(latitude, longitude, label,
                        state != null && state.isE2eeEnabled())
                .show(fragment.getChildFragmentManager(), SharedContentSheet.TAG);
    }

    /**
     * Opens an ephemeral live session for the fix the sheet already confirmed and
     * hands it to the foreground service once the server accepts it. The watch
     * disposes itself on the first terminal state, which every start reaches.
     */
    public void onShareLiveLocationRequested(
            double latitude, double longitude, long durationSeconds) {
        if (conversationId.isEmpty()) {
            return;
        }
        ChatViewModel.UiState state = currentState.get();
        if (state != null && state.isE2eeEnabled()) {
            if (fragment.isAdded() && binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(),
                        R.string.live_location_unavailable, Snackbar.LENGTH_LONG).show();
            }
            return;
        }
        // One active session at a time: starting in this conversation while another
        // conversation is already broadcasting would hijack the shared sender.
        LiveLocationSender.Share active = liveLocationSender.current();
        if (active.isSharing() && !conversationId.equals(active.conversationId())) {
            if (fragment.isAdded() && binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(),
                        R.string.live_location_unavailable, Snackbar.LENGTH_LONG).show();
            }
            return;
        }
        if (active.isInFlight() && !conversationId.equals(active.conversationId())) {
            if (fragment.isAdded() && binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(),
                        R.string.live_location_unavailable, Snackbar.LENGTH_LONG).show();
            }
            return;
        }
        if (conversationId.equals(active.conversationId())
                && (active.isSharing() || active.isInFlight())) {
            return;
        }
        liveLocationSender.startSharing(conversationId, durationSeconds, latitude, longitude);
        final io.reactivex.rxjava3.disposables.Disposable[] watch =
                new io.reactivex.rxjava3.disposables.Disposable[1];
        watch[0] = liveLocationSender.shares()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(share -> {
                    // Only this conversation's session may drive the service, the
                    // transcript pin, and the started snackbar; other conversations'
                    // emissions are ignored without disposing the watch.
                    if (!conversationId.equals(share.conversationId())) {
                        return;
                    }
                    if (share.isSharing()) {
                        if (fragment.isAdded()) {
                            com.nexachat.feature.chat.live.service.LiveLocationShareService
                                    .start(fragment.requireContext());
                            // Transcript anchor: a plain shared-location message carrying the
                            // server-normalized first fix, so a client that never saw the
                            // ephemeral frame, or a member who joins later, still has a pin.
                            viewModel.sendSharedContent(new SharedContent.Location(
                                    share.lat(), share.lon(), null));
                            if (binding != null) {
                                feedback.anchoredSnackbar(binding.getRoot(),
                                        R.string.live_location_started, Snackbar.LENGTH_LONG)
                                        .show();
                            }
                        }
                        watch[0].dispose();
                        return;
                    }
                    if (share.phase()
                            == LiveLocationSender.Phase.IDLE
                            && share.failure() != null) {
                        if (fragment.isAdded() && binding != null) {
                            feedback.anchoredSnackbar(binding.getRoot(),
                                    liveFailureMessage(share.failure()), Snackbar.LENGTH_LONG)
                                    .show();
                        }
                        watch[0].dispose();
                    }
                }, ignored -> { });
        if (!watch[0].isDisposed()) {
            subscriptions.add(watch[0]);
        }
    }

    /** One message per refusal class the server distinguishes on the wire. */
    private static int liveFailureMessage(@NonNull String failure) {
        return switch (failure) {
            case "RATE_LIMITED" -> R.string.live_location_rate_limited;
            case "BLOCKED" -> R.string.live_location_blocked;
            case LiveLocationSender.FAILURE_NETWORK ->
                    R.string.live_location_start_failed;
            default -> R.string.live_location_unavailable;
        };
    }

    /**
     * One banner for both sides of an ephemeral session: the sharer's own
     * countdown with a stop control, otherwise a notice that a peer is still
     * broadcasting. A 1 Hz tick reads the sender and the frame tracker, so the
     * countdown ends when the server's absolute deadline passes even if no
     * further frame ever arrives.
     */
    public void observeLiveLocationBanner() {
        binding.liveLocationBanner.setOnClickListener(v -> {
            if (!fragment.isAdded() || conversationId.isEmpty()) {
                return;
            }
            if (fragment.getChildFragmentManager().findFragmentByTag(
                    com.nexachat.feature.chat.map.ui.LocationViewerDialog.TAG) != null) {
                return;
            }
            ChatViewModel.UiState state = currentState.get();
            com.nexachat.feature.chat.map.ui.LocationViewerDialog.newLiveInstance(
                            conversationId, state != null && state.isE2eeEnabled())
                    .show(fragment.getChildFragmentManager(),
                            com.nexachat.feature.chat.map.ui.LocationViewerDialog.TAG);
        });
        binding.liveLocationStopButton.setOnClickListener(v -> liveLocationSender.stopSharing());
        subscriptions.add(io.reactivex.rxjava3.core.Flowable
                .interval(0L, 1L, java.util.concurrent.TimeUnit.SECONDS,
                        AndroidSchedulers.mainThread())
                .subscribe(tick -> renderLiveLocationBanner(), ignored -> { }));
    }

    private void renderLiveLocationBanner() {
        if (binding == null) {
            return;
        }
        long now = System.currentTimeMillis();
        LiveLocationSender.Share share = liveLocationSender.current();
        if (share.isSharing() && conversationId.equals(share.conversationId())) {
            showLiveBanner(fragment.getString(R.string.live_location_self_banner,
                    com.nexachat.feature.chat.live.model.LiveLocationRules.formatRemaining(
                            share.remainingSeconds(now))), true);
            return;
        }
        long latestPeerSeconds = 0L;
        if (!conversationId.isEmpty()) {
            for (LiveLocationTracker.LiveSession peer
                    : liveLocationTracker.current(conversationId)) {
                latestPeerSeconds = Math.max(latestPeerSeconds, peer.remainingSeconds(now));
            }
        }
        if (latestPeerSeconds > 0L) {
            showLiveBanner(fragment.getString(R.string.live_location_peer_banner,
                    com.nexachat.feature.chat.live.model.LiveLocationRules.formatRemaining(
                            latestPeerSeconds)), false);
            return;
        }
        binding.liveLocationBanner.setVisibility(View.GONE);
    }

    private void showLiveBanner(@NonNull String text, boolean stoppable) {
        binding.liveLocationBanner.setVisibility(View.VISIBLE);
        binding.liveLocationBannerText.setText(text);
        binding.liveLocationStopButton.setVisibility(stoppable ? View.VISIBLE : View.GONE);
    }

    public void onOpenMap(@NonNull SharedContent.Location location, boolean encrypted) {
        if (!fragment.isAdded()) {
            return;
        }
        if (fragment.getChildFragmentManager().findFragmentByTag(
                com.nexachat.feature.chat.map.ui.LocationViewerDialog.TAG) != null) {
            return;
        }
        ChatViewModel.UiState state = currentState.get();
        boolean endToEndEncrypted = encrypted || (state != null && state.isE2eeEnabled());
        com.nexachat.feature.chat.map.ui.LocationViewerDialog.newInstance(
                        location, conversationId.isEmpty() ? null : conversationId,
                        endToEndEncrypted)
                .show(fragment.getChildFragmentManager(),
                        com.nexachat.feature.chat.map.ui.LocationViewerDialog.TAG);
    }

    public void detach() {
        subscriptions.dispose();
        binding = null;
        if (locationFetchSignal != null) {
            locationFetchSignal.cancel();
            locationFetchSignal = null;
        }
        locationFetchInFlight = false;
    }
}
