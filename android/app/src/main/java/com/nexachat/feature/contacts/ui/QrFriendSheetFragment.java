package com.nexachat.feature.contacts.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.support.Contact;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.databinding.SheetQrFriendBinding;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.inject.Inject;
import com.nexachat.feature.contacts.model.QrFriendCodec;
import com.nexachat.feature.contacts.model.SelfContactGuard;
/**
 * Bottom sheet for showing the caller's NexaChat QR card and scanning a
 * friend's QR code (via Camera2 or gallery photo) to add them by {@code userId} (R4).
 */
@AndroidEntryPoint
public final class QrFriendSheetFragment extends NexaBottomSheetFragment {

    public static final String TAG = "qr_friend_sheet";

    private static final String ARG_USER_ID = "userId";
    private static final String ARG_DISPLAY_NAME = "displayName";
    private static final String ARG_START_SCAN = "startOnScan";
    private static final String ARG_PRE_SCANNED_USER_ID = "scannedUserId";
    private static final String STATE_PENDING_EXTERNAL_SCAN = "pendingExternalScanPayload";
    private static final String PREFS_CAMERA_PERMISSION = "qr_camera_permission";
    private static final String KEY_CAMERA_REQUESTED = "camera_requested";
    private static final long SCAN_THROTTLE_MS = 250L;

    @Inject public ContactsRepository contactsRepository;

    private SheetQrFriendBinding binding;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean resolvingTarget = new AtomicBoolean(false);

    @Nullable private String ownUserId;
    @Nullable private String ownDisplayName;
    @Nullable private String lastResolvedFriendId;
    @Nullable private String pendingExternalScanPayload;
    @Nullable private AlertDialog externalScanDialog;
    @Nullable private AlertDialog cameraPermissionDialog;
    private boolean scanMode;

    @Nullable private HandlerThread cameraThread;
    @Nullable private Handler cameraHandler;
    @Nullable private CameraDevice cameraDevice;
    @Nullable private CameraCaptureSession captureSession;
    @Nullable private ImageReader imageReader;
    @Nullable private Surface previewSurface;
    /** Bumped on every stop/start so stale camera callbacks can detect their generation. */
    private volatile int cameraGeneration;
    private final Object cameraLock = new Object();
    private long lastDecodeAttemptMs;
    private boolean openingCamera;

    private final ActivityResultLauncher<String> cameraPermissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (binding == null) return;
                        if (Boolean.TRUE.equals(granted)) {
                            hideCameraPermissionBlocked();
                            tryStartCamera();
                        } else {
                            showCameraPermissionBlocked();
                        }
                    });

    private final ActivityResultLauncher<PickVisualMediaRequest> galleryPicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickVisualMedia(),
                    uri -> {
                        if (uri != null) {
                            decodeGalleryImage(uri);
                        }
                    });

    @NonNull
    public static QrFriendSheetFragment newInstance(
            @Nullable String userId,
            @Nullable String displayName,
            boolean startOnScan) {
        return newInstance(userId, displayName, startOnScan, null);
    }

    @NonNull
    public static QrFriendSheetFragment forScannedUser(@NonNull String scannedUserId) {
        return newInstance(null, null, false, scannedUserId);
    }

    @NonNull
    private static QrFriendSheetFragment newInstance(
            @Nullable String userId,
            @Nullable String displayName,
            boolean startOnScan,
            @Nullable String scannedUserId) {
        QrFriendSheetFragment sheet = new QrFriendSheetFragment();
        Bundle args = new Bundle();
        args.putString(ARG_USER_ID, userId);
        args.putString(ARG_DISPLAY_NAME, displayName);
        args.putBoolean(ARG_START_SCAN, startOnScan);
        args.putString(ARG_PRE_SCANNED_USER_ID, scannedUserId);
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetQrFriendBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applySheetInsets(view);

        Bundle args = getArguments();
        ownUserId = args == null ? null : args.getString(ARG_USER_ID);
        ownDisplayName = args == null ? null : args.getString(ARG_DISPLAY_NAME);
        scanMode = args != null && args.getBoolean(ARG_START_SCAN, false);
        String preScanned = args == null ? null : args.getString(ARG_PRE_SCANNED_USER_ID);
        if (args != null) {
            args.remove(ARG_PRE_SCANNED_USER_ID);
        }
        if (savedInstanceState != null) {
            String restoredPending = savedInstanceState.getString(STATE_PENDING_EXTERNAL_SCAN);
            if (restoredPending != null && !restoredPending.isBlank()) {
                preScanned = restoredPending;
            }
        }

        binding.qrModeToggle.check(scanMode ? R.id.qrTabScan : R.id.qrTabMyCode);
        binding.qrModeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || binding == null) return;
            setScanMode(checkedId == R.id.qrTabScan);
        });

        binding.copyQrLinkButton.setOnClickListener(v -> copyOwnProfileLink());
        binding.shareQrLinkButton.setOnClickListener(v -> shareOwnProfileLink());
        binding.qrPickGalleryButton.setOnClickListener(v -> {
            try {
                galleryPicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build());
            } catch (ActivityNotFoundException ignored) {
                showStatus(getString(R.string.error_attachment_open), true, false);
            }
        });
        binding.qrOpenChatButton.setOnClickListener(v -> openFriendChat());

        binding.qrCameraPreview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(
                    @NonNull SurfaceTexture surface, int width, int height) {
                if (scanMode) {
                    tryStartCamera();
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(
                    @NonNull SurfaceTexture surface, int width, int height) { }

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                stopCamera();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) { }
        });

        ensureOwnIdentityLoaded();
        renderMyQrCard();
        applyModeVisibility();
        if (scanMode) {
            ensureCameraPermissionAndStart();
        }

        if (preScanned != null && !preScanned.isBlank()) {
            confirmExternalScan(preScanned);
        }
    }

    /**
     * External links can launch the app with a chosen profile id while the
     * owner is signed in. Require an explicit confirmation before turning that
     * launch into a contact mutation.
     */
    private void confirmExternalScan(@NonNull String payload) {
        if (QrFriendCodec.extractUserId(payload) == null) {
            pendingExternalScanPayload = null;
            handleDecodedPayload(payload);
            return;
        }
        if (!isAdded()) {
            return;
        }
        pendingExternalScanPayload = payload;
        if (externalScanDialog != null && externalScanDialog.isShowing()) {
            return;
        }
        externalScanDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.qr_confirm_add_title)
                .setMessage(R.string.qr_confirm_add_message)
                .setNegativeButton(R.string.action_cancel,
                        (dialog, which) -> pendingExternalScanPayload = null)
                .setPositiveButton(R.string.qr_confirm_add_button, (dialog, which) -> {
                    String confirmed = pendingExternalScanPayload;
                    pendingExternalScanPayload = null;
                    if (confirmed != null) {
                        handleDecodedPayload(confirmed);
                    }
                })
                .setOnCancelListener(dialog -> pendingExternalScanPayload = null)
                .setOnDismissListener(dialog -> {
                    if (externalScanDialog == dialog) {
                        externalScanDialog = null;
                    }
                })
                .show();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (pendingExternalScanPayload != null) {
            outState.putString(STATE_PENDING_EXTERNAL_SCAN, pendingExternalScanPayload);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (scanMode && binding != null && binding.qrCameraPreview.isAvailable()) {
            tryStartCamera();
        }
    }

    @Override
    public void onPause() {
        stopCamera();
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        stopCamera();
        mainHandler.removeCallbacksAndMessages(null);
        disposables.clear();
        // A scan request disposed by rotation must not leave the recreated camera
        // frame listener permanently locked out of decoding.
        resolvingTarget.set(false);
        if (externalScanDialog != null) {
            externalScanDialog.dismiss();
            externalScanDialog = null;
        }
        if (cameraPermissionDialog != null) {
            cameraPermissionDialog.dismiss();
            cameraPermissionDialog = null;
        }
        binding = null;
        super.onDestroyView();
    }

    private void setScanMode(boolean nextScanMode) {
        scanMode = nextScanMode;
        applyModeVisibility();
        if (scanMode) {
            ensureCameraPermissionAndStart();
        } else {
            stopCamera();
        }
    }

    private void applyModeVisibility() {
        if (binding == null) return;
        binding.myQrContainer.setVisibility(scanMode ? View.GONE : View.VISIBLE);
        binding.scanQrContainer.setVisibility(scanMode ? View.VISIBLE : View.GONE);
    }

    private void ensureOwnIdentityLoaded() {
        if (ownUserId != null && !ownUserId.isBlank()) {
            return;
        }
        disposables.add(contactsRepository.getMe()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (binding == null) return;
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof UserDto me) {
                        ownUserId = me.getId();
                        ownDisplayName = me.getDisplayName();
                        renderMyQrCard();
                    }
                }, ignored -> { }));
    }

    private void renderMyQrCard() {
        if (binding == null) return;
        binding.myQrName.setText(ownDisplayName == null ? "" : ownDisplayName);
        boolean hasId = ownUserId != null && !ownUserId.isBlank();
        binding.copyQrLinkButton.setEnabled(hasId);
        binding.shareQrLinkButton.setEnabled(hasId);
        if (!hasId) {
            binding.myQrImage.setImageDrawable(null);
            return;
        }
        final String targetId = ownUserId;
        int sizePx = Math.round(220f * getResources().getDisplayMetrics().density);
        disposables.add(Single.fromCallable(() -> QrFriendCodec.createQrBitmap(
                        QrFriendCodec.encodeUserUri(targetId), sizePx))
                .subscribeOn(Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(bitmap -> {
                    if (binding != null && bitmap != null) {
                        binding.myQrImage.setImageBitmap(bitmap);
                    }
                }, ignored -> { }));
    }

    private void copyOwnProfileLink() {
        if (binding == null || ownUserId == null || ownUserId.isBlank()) return;
        String url;
        try {
            url = QrFriendCodec.shareUserUrl(ownUserId);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.qr_my_code_title), url));
            Snackbar.make(binding.getRoot(), R.string.qr_link_copied, Snackbar.LENGTH_SHORT).show();
        }
    }

    private void shareOwnProfileLink() {
        if (ownUserId == null || ownUserId.isBlank()) return;
        String url;
        try {
            url = QrFriendCodec.shareUserUrl(ownUserId);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, url);
        try {
            startActivity(Intent.createChooser(send, getString(R.string.qr_share_link)));
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
            showStatus(getString(R.string.error_generic), true, false);
        }
    }

    private void decodeGalleryImage(@NonNull Uri uri) {
        if (binding == null || !isAdded()) return;
        showStatus(getString(R.string.qr_adding_friend), false, true);
        // Resolve the context on the main thread before the IO callable: a
        // detached fragment must not throw from requireContext() on a worker
        // thread, and the ContentResolver only needs the application context.
        final Context decodeContext = requireContext().getApplicationContext();
        disposables.add(Single.fromCallable(() -> {
                    Bitmap bitmap = decodeBoundedBitmap(decodeContext, uri);
                    if (bitmap == null) {
                        return "";
                    }
                    try {
                        String decoded = QrFriendCodec.decodeFromBitmap(bitmap);
                        return decoded == null ? "" : decoded;
                    } finally {
                        bitmap.recycle();
                    }
                })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(decoded -> {
                    if (binding == null) return;
                    if (decoded.isBlank()) {
                        showStatus(getString(R.string.qr_invalid_code), true, false);
                    } else {
                        handleDecodedPayload(decoded);
                    }
                }, err -> {
                    if (binding != null) {
                        showStatus(getString(R.string.qr_invalid_code), true, false);
                    }
                }));
    }

    @Nullable
    private static Bitmap decodeBoundedBitmap(@NonNull Context context, @NonNull Uri uri)
            throws java.io.IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream probe = context.getContentResolver().openInputStream(uri)) {
            if (probe == null) return null;
            BitmapFactory.decodeStream(probe, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while ((longest / sample) > 1024) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (stream == null) return null;
            return BitmapFactory.decodeStream(stream, null, opts);
        }
    }

    private void handleDecodedPayload(@NonNull String rawPayload) {
        if (!isAdded() || binding == null) {
            return;
        }
        String targetId = QrFriendCodec.extractUserId(rawPayload);
        if (targetId == null) {
            showStatus(getString(R.string.qr_invalid_code), true, false);
            return;
        }
        if (ownUserId != null && SelfContactGuard.isOwnId(targetId, ownUserId)) {
            showStatus(getString(R.string.qr_self_error), true, false);
            return;
        }
        if (!resolvingTarget.compareAndSet(false, true)) {
            return;
        }
        stopCamera();
        lastResolvedFriendId = targetId;
        if (binding != null) {
            binding.qrOpenChatButton.setVisibility(View.GONE);
            showStatus(getString(R.string.qr_adding_friend), false, true);
        }
        disposables.add(contactsRepository.getMe()
                .subscribeOn(Schedulers.io())
                .flatMap(meResult -> {
                    if (meResult instanceof Result.Success<?> success
                            && success.getValue() instanceof UserDto me) {
                        ownUserId = me.getId();
                        if (SelfContactGuard.isOwnId(targetId, me.getId())) {
                            return Single.just(Result.<Contact>failure(
                                    new ApiError.Unknown(SelfContactGuard.ERROR_CODE)));
                        }
                    }
                    return contactsRepository.addContactByUserId(targetId);
                })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    resolvingTarget.set(false);
                    if (binding == null) return;
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof Contact added) {
                        showStatus(getString(R.string.qr_friend_added, added.getPrimaryLabel()),
                                false, false);
                        binding.qrOpenChatButton.setVisibility(View.VISIBLE);
                    } else if (result instanceof Result.Failure<?> failure) {
                        ApiError error = failure.getError();
                        if (error instanceof ApiError.PhoneExists) {
                            showStatus(getString(R.string.qr_already_friends), false, false);
                            binding.qrOpenChatButton.setVisibility(View.VISIBLE);
                        } else if (error instanceof ApiError.Unknown unknown
                                && SelfContactGuard.ERROR_CODE.equals(unknown.getCode())) {
                            showStatus(getString(R.string.qr_self_error), true, false);
                        } else {
                            showStatus(getString(R.string.qr_add_friend_failed), true, false);
                        }
                    }
                }, err -> {
                    resolvingTarget.set(false);
                    if (binding != null) {
                        showStatus(getString(R.string.qr_add_friend_failed), true, false);
                    }
                }));
    }

    private void openFriendChat() {
        String friendId = lastResolvedFriendId;
        if (friendId == null || friendId.isBlank() || binding == null) return;
        binding.qrOpenChatButton.setEnabled(false);
        disposables.add(contactsRepository.openDirectConversation(friendId, null)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (binding == null) return;
                    binding.qrOpenChatButton.setEnabled(true);
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof String conversationId) {
                        if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved()) {
                            return;
                        }
                        // Resolve and verify the NavController before dismissing: once the
                        // sheet is dismissed the nav lookup can no longer succeed.
                        NavController nav;
                        try {
                            nav = NavHostFragment.findNavController(this);
                        } catch (IllegalStateException noNavHost) {
                            return;
                        }
                        if (nav.getCurrentDestination() == null) {
                            return;
                        }
                        Bundle navArgs = new Bundle();
                        navArgs.putString("conversationId", conversationId);
                        nav.navigate(R.id.chatFragment, navArgs);
                        dismissAllowingStateLoss();
                    } else {
                        showStatus(getString(R.string.qr_add_friend_failed), true, false);
                    }
                }, err -> {
                    if (binding != null) {
                        binding.qrOpenChatButton.setEnabled(true);
                        showStatus(getString(R.string.qr_add_friend_failed), true, false);
                    }
                }));
    }

    private void showStatus(@NonNull String message, boolean error, boolean loading) {
        if (binding == null) return;
        binding.qrProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.qrStatusMessage.setText(message.trim());
        binding.qrStatusMessage.setTextColor(MaterialColors.getColor(
                binding.qrStatusMessage,
                error ? androidx.appcompat.R.attr.colorError
                        : com.google.android.material.R.attr.colorOnSurface));
        binding.qrStatusMessage.setVisibility(message.isBlank() ? View.GONE : View.VISIBLE);
    }

    private void ensureCameraPermissionAndStart() {
        if (!isAdded() || binding == null) return;
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            hideCameraPermissionBlocked();
            if (binding.qrCameraPreview.isAvailable()) {
                tryStartCamera();
            }
            return;
        }
        boolean rationale = shouldShowRequestPermissionRationale(Manifest.permission.CAMERA);
        if (!rationale && cameraPermissionRequested()) {
            // Permanently denied: relaunching the request would resolve denied
            // immediately and leave the sheet stuck with a dead hint.
            showCameraPermissionBlocked();
            return;
        }
        if (rationale) {
            binding.qrScanHint.setText(R.string.qr_camera_permission_required);
            binding.qrScanHint.setOnClickListener(v -> openAppSettings());
        }
        markCameraPermissionRequested();
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
    }

    private void showCameraPermissionBlocked() {
        if (binding == null || !isAdded()) return;
        binding.qrScanHint.setText(getString(R.string.qr_permission_action,
                getString(R.string.qr_camera_permission_required), getString(R.string.action_open_app_settings)));
        binding.qrScanHint.setTextColor(MaterialColors.getColor(
                binding.qrScanHint, androidx.appcompat.R.attr.colorPrimary));
        binding.qrScanHint.setClickable(true);
        binding.qrScanHint.setFocusable(true);
        binding.qrScanHint.setOnClickListener(v -> openAppSettings());
        if (cameraPermissionDialog != null && cameraPermissionDialog.isShowing()) {
            return;
        }
        cameraPermissionDialog = new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.qr_camera_permission_required)
                .setPositiveButton(R.string.action_open_app_settings,
                        (dialog, which) -> openAppSettings())
                .setNegativeButton(R.string.action_cancel, null)
                .setOnDismissListener(dialog -> {
                    if (cameraPermissionDialog == dialog) {
                        cameraPermissionDialog = null;
                    }
                })
                .show();
    }

    private void hideCameraPermissionBlocked() {
        if (binding == null) return;
        if (cameraPermissionDialog != null) {
            cameraPermissionDialog.dismiss();
            cameraPermissionDialog = null;
        }
        binding.qrScanHint.setText(R.string.qr_scan_hint);
        binding.qrScanHint.setTextColor(MaterialColors.getColor(
                binding.qrScanHint, com.google.android.material.R.attr.colorOnSurfaceVariant));
        binding.qrScanHint.setOnClickListener(null);
        binding.qrScanHint.setClickable(false);
        binding.qrScanHint.setFocusable(false);
    }

    private void openAppSettings() {
        if (!isAdded()) return;
        try {
            startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + requireContext().getPackageName())));
        } catch (ActivityNotFoundException ignored) {
            // No system settings handler; the hint still explains the requirement.
        }
    }

    private boolean cameraPermissionRequested() {
        return requireContext()
                .getSharedPreferences(PREFS_CAMERA_PERMISSION, Context.MODE_PRIVATE)
                .getBoolean(KEY_CAMERA_REQUESTED, false);
    }

    private void markCameraPermissionRequested() {
        requireContext()
                .getSharedPreferences(PREFS_CAMERA_PERMISSION, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_CAMERA_REQUESTED, true).apply();
    }

    @SuppressWarnings("MissingPermission")
    private void tryStartCamera() {
        if (!isAdded() || binding == null || !scanMode) {
            return;
        }
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        SurfaceTexture texture = binding.qrCameraPreview.getSurfaceTexture();
        if (texture == null) {
            return;
        }
        CameraManager manager = requireContext().getSystemService(CameraManager.class);
        if (manager == null) return;
        final Handler localHandler;
        synchronized (cameraLock) {
            if (openingCamera || cameraDevice != null) {
                return;
            }
            final int generation = ++cameraGeneration;
            openingCamera = true;
            try {
                String backCameraId = findBackCameraId(manager);
                if (backCameraId == null) {
                    openingCamera = false;
                    return;
                }
                Size previewSize = choosePreviewSize(manager, backCameraId);
                texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());

                ensureCameraThread();
                localHandler = cameraHandler;
                imageReader = ImageReader.newInstance(
                        previewSize.getWidth(), previewSize.getHeight(), ImageFormat.YUV_420_888, 2);
                imageReader.setOnImageAvailableListener(reader -> {
                    try (Image image = reader.acquireLatestImage()) {
                        if (image == null || resolvingTarget.get()) return;
                        long now = System.currentTimeMillis();
                        if (now - lastDecodeAttemptMs < SCAN_THROTTLE_MS) return;
                        lastDecodeAttemptMs = now;
                        Image.Plane yPlane = image.getPlanes()[0];
                        ByteBuffer buffer = yPlane.getBuffer();
                        int w = image.getWidth();
                        int h = image.getHeight();
                        int rowStride = yPlane.getRowStride();
                        byte[] yData = new byte[w * h];
                        if (rowStride == w) {
                            buffer.get(yData, 0, w * h);
                        } else {
                            for (int row = 0; row < h; row++) {
                                buffer.position(row * rowStride);
                                buffer.get(yData, row * w, Math.min(w, buffer.remaining()));
                            }
                        }
                        String text = QrFriendCodec.decodeFromYuvPlane(yData, w, h);
                        if (text != null && QrFriendCodec.extractUserId(text) != null) {
                            mainHandler.post(() -> handleDecodedPayload(text));
                        }
                    } catch (RuntimeException ignored) {
                        // Closed mid-frame on teardown.
                    }
                }, localHandler);

                manager.openCamera(backCameraId, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(@NonNull CameraDevice camera) {
                        synchronized (cameraLock) {
                            openingCamera = false;
                            if (generation != cameraGeneration || !isAdded() || binding == null || !scanMode) {
                                // Stale open from a previous generation: close immediately.
                                camera.close();
                                return;
                            }
                            cameraDevice = camera;
                            startPreviewSession(camera, texture, generation);
                        }
                    }

                    @Override
                    public void onDisconnected(@NonNull CameraDevice camera) {
                        synchronized (cameraLock) {
                            openingCamera = false;
                            camera.close();
                            if (cameraDevice == camera) cameraDevice = null;
                        }
                    }

                    @Override
                    public void onError(@NonNull CameraDevice camera, int error) {
                        synchronized (cameraLock) {
                            openingCamera = false;
                            camera.close();
                            if (cameraDevice == camera) cameraDevice = null;
                        }
                    }
                }, localHandler);
            } catch (CameraAccessException | RuntimeException ignored) {
                openingCamera = false;
            }
        }
    }

    private void startPreviewSession(
            @NonNull CameraDevice camera, @NonNull SurfaceTexture texture, int generation) {
        synchronized (cameraLock) {
            if (imageReader == null || cameraHandler == null || generation != cameraGeneration) return;
            try {
                releasePreviewSurface();
                Surface surface = new Surface(texture);
                previewSurface = surface;
                Surface readerSurface = imageReader.getSurface();
                CaptureRequest.Builder builder =
                        camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                builder.addTarget(surface);
                builder.addTarget(readerSurface);
                builder.set(CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                camera.createCaptureSession(
                        Arrays.asList(surface, readerSurface),
                        new CameraCaptureSession.StateCallback() {
                            @Override
                            public void onConfigured(@NonNull CameraCaptureSession session) {
                                synchronized (cameraLock) {
                                    if (generation != cameraGeneration || cameraDevice != camera || !scanMode) {
                                        // Stale session from a stopped generation: close and drop the surface.
                                        session.close();
                                        releasePreviewSurface();
                                        return;
                                    }
                                    captureSession = session;
                                    try {
                                        session.setRepeatingRequest(builder.build(), null, cameraHandler);
                                    } catch (CameraAccessException | IllegalStateException ignored) {
                                    }
                                }
                            }

                            @Override
                            public void onConfigureFailed(@NonNull CameraCaptureSession session) { }
                        },
                        cameraHandler);
            } catch (CameraAccessException | IllegalStateException ignored) {
            }
        }
    }

    private void releasePreviewSurface() {
        Surface surface;
        synchronized (cameraLock) {
            surface = previewSurface;
            previewSurface = null;
        }
        if (surface != null) {
            try {
                surface.release();
            } catch (RuntimeException ignored) { }
        }
    }

    private void stopCamera() {
        HandlerThread thread;
        CameraCaptureSession sessionToClose;
        CameraDevice deviceToClose;
        ImageReader readerToClose;
        synchronized (cameraLock) {
            openingCamera = false;
            cameraGeneration++;
            sessionToClose = captureSession;
            captureSession = null;
            deviceToClose = cameraDevice;
            cameraDevice = null;
            readerToClose = imageReader;
            imageReader = null;
            thread = cameraThread;
            cameraThread = null;
            cameraHandler = null;
        }
        if (sessionToClose != null) {
            try {
                sessionToClose.close();
            } catch (RuntimeException ignored) { }
        }
        if (deviceToClose != null) {
            try {
                deviceToClose.close();
            } catch (RuntimeException ignored) { }
        }
        if (readerToClose != null) {
            try {
                readerToClose.close();
            } catch (RuntimeException ignored) { }
        }
        releasePreviewSurface();
        if (thread != null) {
            thread.quitSafely();
            try {
                // Bounded join so the main thread never blocks indefinitely on teardown.
                thread.join(250L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void ensureCameraThread() {
        if (cameraThread == null) {
            cameraThread = new HandlerThread("qr-scanner");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
        }
    }

    @Nullable
    private static String findBackCameraId(@NonNull CameraManager manager)
            throws CameraAccessException {
        String fallback = null;
        for (String id : manager.getCameraIdList()) {
            if (fallback == null) fallback = id;
            Integer facing = manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                return id;
            }
        }
        return fallback;
    }

    @NonNull
    private static Size choosePreviewSize(
            @NonNull CameraManager manager, @NonNull String cameraId)
            throws CameraAccessException {
        StreamConfigurationMap map = manager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return new Size(640, 480);
        Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
        if (sizes == null || sizes.length == 0) return new Size(640, 480);
        Size best = sizes[0];
        int bestArea = best.getWidth() * best.getHeight();
        for (Size s : sizes) {
            int area = s.getWidth() * s.getHeight();
            if (s.getWidth() <= 1280 && s.getHeight() <= 960
                    && area >= 640 * 480 && (area < bestArea || bestArea > 1280 * 960)) {
                best = s;
                bestArea = area;
            }
        }
        return best;
    }
}
