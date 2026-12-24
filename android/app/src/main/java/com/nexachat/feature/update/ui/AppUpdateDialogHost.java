package com.nexachat.feature.update.ui;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.nexachat.BuildConfig;
import com.nexachat.R;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import com.nexachat.feature.update.service.ApkDownloader;
import com.nexachat.feature.update.service.AppUpdateCoordinator;
import com.nexachat.feature.update.service.AppUpdateManager;
/**
 * Renders the dismissible grace-period banner and non-dismissible post-grace APK upgrade dialog
 * in {@link com.nexachat.core.ui.activity.NexaHostActivity}.
 */
public final class AppUpdateDialogHost {

    private final AppCompatActivity activity;
    private final AppUpdateCoordinator coordinator;
    private final ActivityResultLauncher<Intent> unknownSourcesLauncher;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CompositeDisposable disposables = new CompositeDisposable();

    @Nullable private LinearLayout banner;
    @Nullable private TextView bannerText;
    @Nullable private MaterialButton bannerAction;
    @Nullable private MaterialButton bannerLater;

    @Nullable private AppUpdateManager.Decision latestDecision;
    @Nullable private AlertDialog activeDialog;
    @Nullable private LinearProgressIndicator dialogProgress;
    @Nullable private TextView dialogStatus;
    @Nullable private MaterialButton dialogPrimaryButton;
    @Nullable private MaterialButton dialogLaterButton;
    @Nullable private Disposable activeDownload;
    @Nullable private AppUpdateManager.Metadata pendingPermissionMetadata;
    private boolean downloadInFlight;
    private int currentDialogVersion = -1;
    private boolean currentDialogRequired;
    private boolean pendingOpenFromNotification;
    /** Latest destination seen by the host; async update callbacks must read this, not a captured parameter. */
    private int latestDestinationId;

    public AppUpdateDialogHost(
            @NonNull AppCompatActivity activity,
            @NonNull AppUpdateCoordinator coordinator,
            @NonNull ActivityResultLauncher<Intent> unknownSourcesLauncher) {
        this.activity = activity;
        this.coordinator = coordinator;
        this.unknownSourcesLauncher = unknownSourcesLauncher;
        disposables.add(
                coordinator.liveDecisions()
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                                decision -> renderDecision(decision, this.latestDestinationId),
                                ignored -> { }));
    }

    public void bindBanner(
            @Nullable LinearLayout banner,
            @Nullable TextView bannerText,
            @Nullable MaterialButton bannerAction,
            @Nullable MaterialButton bannerLater) {
        this.banner = banner;
        this.bannerText = bannerText;
        this.bannerAction = bannerAction;
        this.bannerLater = bannerLater;
        if (bannerAction != null) {
            bannerAction.setOnClickListener(v -> onBannerActionClicked());
        }
        if (bannerLater != null) {
            bannerLater.setOnClickListener(v -> onBannerLaterClicked());
        }
    }

    public void checkAndRender(int currentDestinationId) {
        this.latestDestinationId = currentDestinationId;
        if (pendingOpenFromNotification) {
            return;
        }
        AppUpdateManager.Decision cached = coordinator.cachedDecision();
        if (cached != null) {
            renderDecision(cached, currentDestinationId);
        }
        if (!coordinator.shouldPollRemote()) {
            return;
        }
        disposables.add(
                coordinator.checkForUpdate()
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                                // The poll can complete after the user has left the splash
                                // screen; suppressing REQUIRED_BLOCKED on the captured
                                // parameter would drop the mandatory update, so read the
                                // latest destination the host actually knows about.
                                decision -> renderDecision(decision, this.latestDestinationId),
                                ignored -> { }));
    }

    public void openFromNotification() {
        pendingOpenFromNotification = true;
        disposables.add(
                coordinator.forceCheckForUpdate()
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                                ignored -> { },
                                ignored -> {
                                    AppUpdateManager.Decision cached = coordinator.cachedDecision();
                                    if (cached != null) {
                                        renderDecision(cached, this.latestDestinationId);
                                    } else {
                                        pendingOpenFromNotification = false;
                                    }
                                }));
    }

    public void onDestinationChanged(int currentDestinationId) {
        this.latestDestinationId = currentDestinationId;
        if (latestDecision != null) {
            renderDecision(latestDecision, currentDestinationId);
        }
    }

    public void onUnknownSourcesResult() {
        AppUpdateManager.Metadata metadata = pendingPermissionMetadata;
        pendingPermissionMetadata = null;
        if (activity.isFinishing() || activity.isDestroyed() || !BuildConfig.SELF_UPDATE_INSTALL_ENABLED) {
            return;
        }
        AppUpdateManager.Decision recovered = null;
        if (metadata == null) {
            recovered = coordinator.cachedDecision();
            if (recovered != null) {
                metadata = recovered.metadata();
            }
        }
        if (metadata == null) {
            return;
        }
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            if (activeDialog == null || !activeDialog.isShowing()) {
                AppUpdateManager.Decision toShow = recovered != null ? recovered : latestDecision;
                if (toShow != null) {
                    showOrUpdateDialog(toShow,
                            toShow.status() == AppUpdateManager.Status.REQUIRED_BLOCKED);
                }
            }
            startDirectDownload(metadata);
        } else if (dialogStatus != null) {
            dialogStatus.setVisibility(View.VISIBLE);
            dialogStatus.setText(R.string.app_update_permission_required);
        }
    }

    public void destroy() {
        mainHandler.removeCallbacksAndMessages(null);
        disposables.clear();
        if (activeDownload != null && !activeDownload.isDisposed()) {
            activeDownload.dispose();
        }
        activeDownload = null;
        pendingPermissionMetadata = null;
        downloadInFlight = false;
        pendingOpenFromNotification = false;
        dismissDialog();
    }

    private void renderDecision(
            @NonNull AppUpdateManager.Decision decision, int currentDestinationId) {
        this.latestDecision = decision;
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        if (decision.status() == AppUpdateManager.Status.UP_TO_DATE
                || decision.metadata() == null) {
            pendingOpenFromNotification = false;
            hideBanner();
            dismissDialog();
            return;
        }
        if (decision.status() == AppUpdateManager.Status.REQUIRED_BLOCKED) {
            hideBanner();
            if (currentDestinationId != 0 && currentDestinationId != R.id.splashFragment) {
                pendingOpenFromNotification = false;
                showOrUpdateDialog(decision, true);
            }
            return;
        }
        if (pendingOpenFromNotification
                && currentDestinationId != 0
                && currentDestinationId != R.id.splashFragment) {
            pendingOpenFromNotification = false;
            hideBanner();
            showOrUpdateDialog(decision, false);
            return;
        }
        // Grace period
        boolean suppressedScreen = currentDestinationId == 0
                || currentDestinationId == R.id.splashFragment
                || currentDestinationId == R.id.loginFragment
                || currentDestinationId == R.id.registerFragment
                || currentDestinationId == R.id.forgotPasswordFragment
                || currentDestinationId == R.id.completeProfileFragment
                || currentDestinationId == R.id.shortVideoFragment;
        if (!suppressedScreen && coordinator.shouldShowGraceBanner(decision)) {
            showBanner(decision);
        } else {
            hideBanner();
        }
    }

    private void showBanner(@NonNull AppUpdateManager.Decision decision) {
        if (banner == null || bannerText == null) {
            return;
        }
        int remaining = Math.max(1, decision.graceDaysRemaining());
        bannerText.setText(activity.getResources().getQuantityString(
                R.plurals.app_update_days_remaining, remaining, remaining));
        banner.setVisibility(View.VISIBLE);
    }

    private void hideBanner() {
        if (banner != null) {
            banner.setVisibility(View.GONE);
        }
    }

    private void onBannerActionClicked() {
        if (latestDecision == null || latestDecision.metadata() == null) {
            return;
        }
        if (!BuildConfig.SELF_UPDATE_INSTALL_ENABLED) {
            openPlayStoreOrReleasePage(latestDecision.metadata());
            return;
        }
        showOrUpdateDialog(latestDecision, false);
    }

    private void onBannerLaterClicked() {
        if (latestDecision != null && latestDecision.metadata() != null) {
            coordinator.snoozeGraceBanner(latestDecision.metadata());
        }
        hideBanner();
    }

    private void showOrUpdateDialog(
            @NonNull AppUpdateManager.Decision decision, boolean required) {
        AppUpdateManager.Metadata metadata = decision.metadata();
        if (metadata == null) {
            return;
        }
        if (activeDialog != null
                && activeDialog.isShowing()
                && currentDialogVersion == metadata.latestVersionCode()
                && currentDialogRequired == required) {
            return;
        }
        dismissDialog();

        View root = LayoutInflater.from(activity).inflate(R.layout.dialog_app_update, null);
        TextView title = root.findViewById(R.id.updateDialogTitle);
        TextView version = root.findViewById(R.id.updateDialogVersion);
        TextView body = root.findViewById(R.id.updateDialogBody);
        TextView notesHeader = root.findViewById(R.id.updateDialogNotesHeader);
        TextView notes = root.findViewById(R.id.updateDialogNotes);
        dialogProgress = root.findViewById(R.id.updateDialogProgress);
        dialogStatus = root.findViewById(R.id.updateDialogStatus);
        dialogLaterButton = root.findViewById(R.id.updateDialogLaterButton);
        dialogPrimaryButton = root.findViewById(R.id.updateDialogPrimaryButton);

        String displayVersion = metadata.latestVersionName().isEmpty()
                ? String.valueOf(metadata.latestVersionCode())
                : metadata.latestVersionName();
        version.setText(activity.getString(R.string.app_update_version_label, displayVersion));

        if (required) {
            title.setText(R.string.app_update_required_title);
            body.setText(decision.blockReason() == AppUpdateManager.BlockReason.MIN_SUPPORTED_VERSION
                    ? activity.getString(R.string.app_update_min_supported_body, displayVersion)
                    : activity.getString(R.string.app_update_required_body, displayVersion));
            dialogLaterButton.setVisibility(View.GONE);
        } else {
            title.setText(R.string.app_update_grace_title);
            int remaining = Math.max(1, decision.graceDaysRemaining());
            body.setText(activity.getResources().getQuantityString(
                    R.plurals.app_update_days_remaining, remaining, remaining));
            dialogLaterButton.setVisibility(View.VISIBLE);
            dialogLaterButton.setOnClickListener(v -> {
                coordinator.snoozeGraceBanner(metadata);
                hideBanner();
                dismissDialog();
            });
        }

        if (!metadata.releaseNotes().isEmpty()) {
            notesHeader.setVisibility(View.VISIBLE);
            notes.setVisibility(View.VISIBLE);
            notes.setText(metadata.releaseNotes());
        }

        dialogPrimaryButton.setText(BuildConfig.SELF_UPDATE_INSTALL_ENABLED
                ? R.string.app_update_install_now
                : R.string.app_update_open_store);
        dialogPrimaryButton.setOnClickListener(v -> {
            if (!BuildConfig.SELF_UPDATE_INSTALL_ENABLED) {
                openPlayStoreOrReleasePage(metadata);
                return;
            }
            triggerDirectInstall(metadata);
        });

        View scrollable = com.nexachat.feature.ui.model.FormDialogs.scrollableBody(root);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setView(scrollable)
                .setCancelable(!required)
                .create();
        dialog.setCanceledOnTouchOutside(!required);
        dialog.setOnCancelListener(ignored -> cancelInFlightDownloadOnDialogClose());
        dialog.setOnDismissListener(ignored -> cancelInFlightDownloadOnDialogClose());
        activeDialog = dialog;
        currentDialogVersion = metadata.latestVersionCode();
        currentDialogRequired = required;
        dialog.show();
        com.nexachat.feature.ui.model.FormDialogs.fitScrollableContent(dialog, scrollable);
    }

    private void cancelInFlightDownloadOnDialogClose() {
        if (downloadInFlight && activeDownload != null && !activeDownload.isDisposed()) {
            activeDownload.dispose();
            activeDownload = null;
        }
        downloadInFlight = false;
    }

    private void setDialogCancelable(boolean cancelable) {
        if (activeDialog != null) {
            activeDialog.setCancelable(cancelable);
            activeDialog.setCanceledOnTouchOutside(cancelable);
        }
    }

    private void triggerDirectInstall(@NonNull AppUpdateManager.Metadata metadata) {
        if (downloadInFlight) {
            return;
        }
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pendingPermissionMetadata = metadata;
            if (dialogStatus != null) {
                dialogStatus.setVisibility(View.VISIBLE);
                dialogStatus.setText(R.string.app_update_permission_required);
            }
            Intent settingsIntent = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName()));
            try {
                unknownSourcesLauncher.launch(settingsIntent);
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                if (dialogStatus != null) {
                    dialogStatus.setVisibility(View.VISIBLE);
                    dialogStatus.setText(R.string.app_update_download_failed);
                }
            }
            return;
        }
        startDirectDownload(metadata);
    }

    private void startDirectDownload(@NonNull AppUpdateManager.Metadata metadata) {
        if (downloadInFlight || metadata.apkUrl().isEmpty()) {
            if (dialogStatus != null) {
                dialogStatus.setVisibility(View.VISIBLE);
                dialogStatus.setText(R.string.app_update_download_failed);
            }
            return;
        }
        downloadInFlight = true;
        setDialogCancelable(false);
        if (dialogPrimaryButton != null) {
            dialogPrimaryButton.setEnabled(false);
        }
        if (dialogLaterButton != null) {
            dialogLaterButton.setEnabled(false);
        }
        if (dialogProgress != null) {
            dialogProgress.setVisibility(View.VISIBLE);
            dialogProgress.setIndeterminate(true);
        }
        if (dialogStatus != null) {
            dialogStatus.setVisibility(View.VISIBLE);
            dialogStatus.setText(R.string.app_update_downloading_indeterminate);
        }

        if (activeDownload != null && !activeDownload.isDisposed()) {
            activeDownload.dispose();
        }
        activeDownload = coordinator.downloadVerifiedApk(metadata, (downloaded, total) ->
                        mainHandler.post(() -> {
                            if (activity.isFinishing() || activity.isDestroyed()) {
                                return;
                            }
                            if (dialogProgress != null && dialogStatus != null && total > 0L) {
                                int pct = (int) Math.min(100L, (downloaded * 100L) / total);
                                dialogProgress.setIndeterminate(false);
                                dialogProgress.setProgressCompat(pct, true);
                                dialogStatus.setText(activity.getString(
                                        R.string.app_update_downloading, pct));
                            }
                        }))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        apkFile -> {
                            downloadInFlight = false;
                            setDialogCancelable(!currentDialogRequired);
                            if (dialogProgress != null) {
                                dialogProgress.setVisibility(View.GONE);
                            }
                            if (dialogPrimaryButton != null) {
                                dialogPrimaryButton.setEnabled(true);
                                dialogPrimaryButton.setText(R.string.app_update_install_now);
                            }
                            if (dialogLaterButton != null) {
                                dialogLaterButton.setEnabled(true);
                            }
                            try {
                                activity.startActivity(
                                        ApkDownloader.createInstallIntent(activity, apkFile));
                                if (dialogStatus != null) {
                                    dialogStatus.setVisibility(View.VISIBLE);
                                    dialogStatus.setText(R.string.app_update_installing);
                                }
                            } catch (ActivityNotFoundException | SecurityException failure) {
                                if (dialogStatus != null) {
                                    dialogStatus.setVisibility(View.VISIBLE);
                                    dialogStatus.setText(R.string.app_update_download_failed);
                                }
                            }
                        },
                        error -> {
                            downloadInFlight = false;
                            setDialogCancelable(!currentDialogRequired);
                            if (dialogProgress != null) {
                                dialogProgress.setVisibility(View.GONE);
                            }
                            if (dialogStatus != null) {
                                dialogStatus.setVisibility(View.VISIBLE);
                                dialogStatus.setText(R.string.app_update_download_failed);
                            }
                            if (dialogPrimaryButton != null) {
                                dialogPrimaryButton.setEnabled(true);
                                dialogPrimaryButton.setText(R.string.app_update_retry);
                            }
                            if (dialogLaterButton != null) {
                                dialogLaterButton.setEnabled(true);
                            }
                        });
        disposables.add(activeDownload);
    }

    private void openPlayStoreOrReleasePage(@NonNull AppUpdateManager.Metadata metadata) {
        String pkg = activity.getPackageName();
        Intent marketIntent = new Intent(
                Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg));
        try {
            activity.startActivity(marketIntent);
        } catch (ActivityNotFoundException ignored) {
            String fallbackUrl = ApkDownloader.isValidHttpsUrl(metadata.apkUrl())
                    ? metadata.apkUrl()
                    : "https://play.google.com/store/apps/details?id=" + pkg;
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)));
            } catch (ActivityNotFoundException ignoredToo) { }
        }
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            if (activeDialog.isShowing()) {
                activeDialog.dismiss();
            }
            activeDialog = null;
        }
        dialogProgress = null;
        dialogStatus = null;
        dialogPrimaryButton = null;
        dialogLaterButton = null;
        currentDialogVersion = -1;
        currentDialogRequired = false;
    }
}
