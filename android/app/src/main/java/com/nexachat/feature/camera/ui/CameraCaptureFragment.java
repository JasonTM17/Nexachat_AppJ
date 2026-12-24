package com.nexachat.feature.camera.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.CameraEffect;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.chip.Chip;
import com.google.android.material.snackbar.Snackbar;
import com.google.common.util.concurrent.ListenableFuture;
import com.nexachat.R;
import com.nexachat.databinding.FragmentCameraCaptureBinding;
import java.io.File;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.nexachat.feature.camera.model.FilterPreset;
import com.nexachat.feature.camera.service.GlFilterSurfaceProcessor;
/**
 * CameraX 1.4+ photo and video capture screen with a live OpenGL ES 2.0 GLSL {@link GlFilterSurfaceProcessor}
 * shared identically across viewfinder preview, still image capture, and video recording.
 */
public final class CameraCaptureFragment extends Fragment {

    public static final String ARG_RESULT_KEY = "resultKey";
    public static final String ARG_ALLOW_VIDEO = "allowVideo";
    public static final String DEFAULT_RESULT_KEY = "camera_capture_result";
    public static final String EXTRA_MEDIA_URI = "mediaUri";
    public static final String EXTRA_IS_VIDEO = "isVideo";
    private static final String STATE_LENS_FACING = "cameraLensFacing";
    private static final String STATE_VIDEO_MODE = "cameraVideoMode";
    private static final String STATE_FILTER_PRESET = "cameraFilterPreset";

    private FragmentCameraCaptureBinding binding;
    @Nullable private GlFilterSurfaceProcessor filterProcessor;
    @Nullable private ProcessCameraProvider cameraProvider;
    @Nullable private ImageCapture imageCapture;
    @Nullable private VideoCapture<Recorder> videoCapture;
    @Nullable private Recording activeRecording;
    private ExecutorService captureExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int lensFacing = CameraSelector.LENS_FACING_BACK;
    private boolean videoMode;
    private boolean allowVideo = true;
    private boolean photoCaptureInFlight;
    private boolean cameraStartRequested;
    private long recordingStartElapsedMs;
    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (binding == null || activeRecording == null) return;
            long totalSec = Math.max(0L, (SystemClock.elapsedRealtime() - recordingStartElapsedMs) / 1000L);
            binding.cameraRecordingTimer.setText(String.format(
                    Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L));
            mainHandler.postDelayed(this, 500L);
        }
    };

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestMultiplePermissions(),
                    results -> {
                        if (hasCameraPermission()) {
                            hideCameraPermissionPanel();
                            startCamera();
                        } else if (binding != null) {
                            showCameraPermissionPanel();
                        }
                    });

    private final ActivityResultLauncher<String> audioPermissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    granted -> { });

    public CameraCaptureFragment() {
        super(R.layout.fragment_camera_capture);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding = FragmentCameraCaptureBinding.bind(view);
        captureExecutor = Executors.newSingleThreadExecutor();
        filterProcessor = new GlFilterSurfaceProcessor();

        Bundle args = getArguments();
        allowVideo = args == null || args.getBoolean(ARG_ALLOW_VIDEO, true);
        binding.cameraModeVideo.setVisibility(allowVideo ? View.VISIBLE : View.GONE);
        if (savedInstanceState != null) {
            lensFacing = savedInstanceState.getInt(
                    STATE_LENS_FACING, CameraSelector.LENS_FACING_BACK);
            videoMode = allowVideo && savedInstanceState.getBoolean(STATE_VIDEO_MODE, false);
            int ordinal = savedInstanceState.getInt(STATE_FILTER_PRESET, 0);
            FilterPreset[] presets = FilterPreset.values();
            if (ordinal >= 0 && ordinal < presets.length) {
                filterProcessor.setPreset(presets[ordinal]);
            }
        }

        setupFilterChips();
        updateModeButtons();
        binding.cameraPermissionSettings.setOnClickListener(ignored -> openAppSettings());
        binding.cameraPermissionGrant.setOnClickListener(
                ignored -> permissionLauncher.launch(new String[] {Manifest.permission.CAMERA}));

        binding.cameraClose.setOnClickListener(ignored -> NavHostFragment.findNavController(this).navigateUp());
        binding.cameraFilterToggle.setOnClickListener(ignored -> {
            if (binding != null) {
                boolean visible = binding.cameraFilterScroll.getVisibility() == View.VISIBLE;
                binding.cameraFilterScroll.setVisibility(visible ? View.GONE : View.VISIBLE);
            }
        });
        binding.cameraSwitchLens.setOnClickListener(ignored -> {
            if (activeRecording != null || photoCaptureInFlight) return;
            lensFacing = lensFacing == CameraSelector.LENS_FACING_BACK
                    ? CameraSelector.LENS_FACING_FRONT
                    : CameraSelector.LENS_FACING_BACK;
            FilterPreset currentPreset = filterProcessor != null
                    ? filterProcessor.getPreset() : FilterPreset.ORIGINAL;
            if (filterProcessor != null) {
                filterProcessor.release();
            }
            filterProcessor = new GlFilterSurfaceProcessor();
            filterProcessor.setPreset(currentPreset);
            bindCameraUseCases();
        });
        binding.cameraModePhoto.setOnClickListener(ignored -> {
            if (activeRecording != null) return;
            videoMode = false;
            updateModeButtons();
        });
        binding.cameraModeVideo.setOnClickListener(ignored -> {
            if (activeRecording != null || !allowVideo) return;
            videoMode = true;
            updateModeButtons();
            if (!hasAudioPermission()) {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
            }
        });
        binding.cameraShutter.setOnClickListener(ignored -> onShutterTapped());

        if (hasCameraPermission()) {
            startCamera();
        } else {
            permissionLauncher.launch(new String[] {Manifest.permission.CAMERA});
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null && hasCameraPermission() && !cameraStartRequested) {
            hideCameraPermissionPanel();
            startCamera();
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_LENS_FACING, lensFacing);
        outState.putBoolean(STATE_VIDEO_MODE, videoMode);
        outState.putInt(STATE_FILTER_PRESET,
                filterProcessor == null ? 0 : filterProcessor.getPreset().ordinal());
    }

    private void setupFilterChips() {
        if (binding == null) return;
        binding.cameraFilterChips.removeAllViews();
        FilterPreset activePreset = filterProcessor != null
                ? filterProcessor.getPreset() : FilterPreset.ORIGINAL;
        for (FilterPreset preset : FilterPreset.values()) {
            Chip chip = new Chip(requireContext());
            chip.setId(View.generateViewId());
            chip.setText(preset.getLabelRes());
            chip.setCheckable(true);
            chip.setChecked(preset == activePreset);
            chip.setEnsureMinTouchTargetSize(true);
            chip.setOnClickListener(v -> {
                if (filterProcessor != null) {
                    filterProcessor.setPreset(preset);
                }
            });
            binding.cameraFilterChips.addView(chip);
        }
    }

    private void updateModeButtons() {
        if (binding == null) return;
        binding.cameraModePhoto.setSelected(!videoMode);
        binding.cameraModeVideo.setSelected(videoMode);
        binding.cameraModePhoto.setAlpha(videoMode ? 0.55f : 1f);
        binding.cameraModeVideo.setAlpha(videoMode ? 1f : 0.55f);
        androidx.core.view.ViewCompat.setStateDescription(binding.cameraModePhoto,
                getString(videoMode ? R.string.a11y_state_off : R.string.a11y_state_on));
        androidx.core.view.ViewCompat.setStateDescription(binding.cameraModeVideo,
                getString(videoMode ? R.string.a11y_state_on : R.string.a11y_state_off));
        boolean recording = activeRecording != null;
        binding.cameraShutter.setImageResource(recording
                ? R.drawable.ic_pause
                : (videoMode ? R.drawable.ic_videocam : R.drawable.ic_camera_alt));
        binding.cameraShutter.setContentDescription(getString(recording
                ? R.string.camera_shutter_video_stop_cd
                : (videoMode ? R.string.camera_shutter_video_start_cd : R.string.camera_shutter_photo_cd)));
        binding.cameraRecordingTimer.setVisibility(recording ? View.VISIBLE : View.INVISIBLE);
    }

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasAudioPermission() {
        return ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void startCamera() {
        if (cameraStartRequested) return;
        cameraStartRequested = true;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(requireContext());
        future.addListener(() -> {
            if (!isAdded() || binding == null) return;
            try {
                cameraProvider = future.get();
                bindCameraUseCases();
            } catch (ExecutionException | InterruptedException error) {
                cameraStartRequested = false;
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                showCaptureError();
            }
        }, ContextCompat.getMainExecutor(requireContext()));
    }

    private void showCameraPermissionPanel() {
        if (binding == null) return;
        binding.cameraPermissionPanel.setVisibility(View.VISIBLE);
        boolean permanentlyDenied = !shouldShowRequestPermissionRationale(
                Manifest.permission.CAMERA);
        binding.cameraPermissionGrant.setVisibility(
                permanentlyDenied ? View.GONE : View.VISIBLE);
        binding.cameraPermissionSettings.setVisibility(
                permanentlyDenied ? View.VISIBLE : View.GONE);
    }

    private void hideCameraPermissionPanel() {
        if (binding != null) {
            binding.cameraPermissionPanel.setVisibility(View.GONE);
        }
    }

    private void openAppSettings() {
        Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", requireContext().getPackageName(), null));
        try {
            startActivity(intent);
        } catch (RuntimeException ignored) {
            showCaptureError();
        }
    }

    private void bindCameraUseCases() {
        if (cameraProvider == null || binding == null) return;
        cameraProvider.unbindAll();
        // Probe both lenses: single-camera devices must not crash on bind and the
        // lens toggle is meaningless without a second lens.
        boolean hasBack = hasLens(CameraSelector.DEFAULT_BACK_CAMERA);
        boolean hasFront = hasLens(CameraSelector.DEFAULT_FRONT_CAMERA);
        if (binding.cameraSwitchLens != null) {
            boolean twoLenses = hasBack && hasFront;
            binding.cameraSwitchLens.setVisibility(twoLenses ? View.VISIBLE : View.GONE);
            binding.cameraSwitchLens.setEnabled(twoLenses);
        }
        if (!hasBack && !hasFront) {
            showCaptureError();
            return;
        }
        if (lensFacing == CameraSelector.LENS_FACING_FRONT && !hasFront) {
            lensFacing = CameraSelector.LENS_FACING_BACK;
        } else if (lensFacing == CameraSelector.LENS_FACING_BACK && !hasBack) {
            lensFacing = CameraSelector.LENS_FACING_FRONT;
        }
        CameraSelector selector = new CameraSelector.Builder().requireLensFacing(lensFacing).build();
        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(binding.cameraPreview.getSurfaceProvider());

        imageCapture = new ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build();
        if (allowVideo) {
            Recorder recorder = new Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD))
                    .build();
            videoCapture = VideoCapture.withOutput(recorder);
        } else {
            videoCapture = null;
        }

        UseCaseGroup.Builder group = new UseCaseGroup.Builder()
                .addUseCase(preview)
                .addUseCase(imageCapture);
        if (videoCapture != null) {
            group.addUseCase(videoCapture);
        }
        if (filterProcessor != null) {
            int targets = CameraEffect.PREVIEW | CameraEffect.IMAGE_CAPTURE
                    | (allowVideo ? CameraEffect.VIDEO_CAPTURE : 0);
            group.addEffect(filterProcessor.createCameraEffect(
                    targets,
                    err -> {
                        if (filterProcessor != null) {
                            filterProcessor.setPreset(FilterPreset.ORIGINAL);
                        }
                    }));
        }
        try {
            cameraProvider.bindToLifecycle(getViewLifecycleOwner(), selector, group.build());
        } catch (IllegalArgumentException unsupportedWithEffect) {
            // Fallback without CameraEffect (and if needed, without VideoCapture) if the device HAL cannot combine targets.
            cameraProvider.unbindAll();
            UseCaseGroup.Builder fallbackBuilder = new UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(imageCapture);
            if (videoCapture != null) {
                fallbackBuilder.addUseCase(videoCapture);
            }
            try {
                cameraProvider.bindToLifecycle(getViewLifecycleOwner(), selector, fallbackBuilder.build());
            } catch (IllegalArgumentException unsupportedWithVideo) {
                cameraProvider.unbindAll();
                videoCapture = null;
                UseCaseGroup photoOnly = new UseCaseGroup.Builder()
                        .addUseCase(preview)
                        .addUseCase(imageCapture)
                        .build();
                try {
                    cameraProvider.bindToLifecycle(getViewLifecycleOwner(), selector, photoOnly);
                } catch (IllegalArgumentException unbindable) {
                    showCaptureError();
                }
            }
        }
    }

    private boolean hasLens(@NonNull CameraSelector selector) {
        ProcessCameraProvider provider = cameraProvider;
        if (provider == null) return false;
        try {
            return provider.hasCamera(selector);
        } catch (androidx.camera.core.CameraInfoUnavailableException
                | RuntimeException ignored) {
            // Conservative fallback: assume present so bind behavior is unchanged.
            return true;
        }
    }

    private void onShutterTapped() {
        if (!hasCameraPermission()) {
            permissionLauncher.launch(new String[] {Manifest.permission.CAMERA});
            return;
        }
        if (videoMode) {
            toggleVideoRecording();
        } else {
            takePhoto();
        }
    }

    private void takePhoto() {
        ImageCapture capture = imageCapture;
        if (capture == null || !isAdded() || photoCaptureInFlight) return;
        photoCaptureInFlight = true;
        File dir = new File(requireContext().getCacheDir(), "camera-capture");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File outFile = new File(dir, "photo-" + UUID.randomUUID() + ".jpg");
        ImageCapture.OutputFileOptions options = new ImageCapture.OutputFileOptions.Builder(outFile).build();
        capture.takePicture(options, captureExecutor, new ImageCapture.OnImageSavedCallback() {
            @Override
            public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                mainHandler.post(() -> {
                    photoCaptureInFlight = false;
                    deliverResult(Uri.fromFile(outFile), false);
                });
            }

            @Override
            public void onError(@NonNull ImageCaptureException exception) {
                //noinspection ResultOfMethodCallIgnored
                outFile.delete();
                mainHandler.post(() -> {
                    photoCaptureInFlight = false;
                    showCaptureError();
                });
            }
        });
    }

    @SuppressLint("MissingPermission")
    private void toggleVideoRecording() {
        if (activeRecording != null) {
            activeRecording.stop();
            return;
        }
        VideoCapture<Recorder> capture = videoCapture;
        if (capture == null || !isAdded()) return;
        File dir = new File(requireContext().getCacheDir(), "camera-capture");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File outFile = new File(dir, "clip-" + UUID.randomUUID() + ".mp4");
        FileOutputOptions fileOptions = new FileOutputOptions.Builder(outFile).build();
        var pending = capture.getOutput().prepareRecording(requireContext(), fileOptions);
        if (hasAudioPermission()) {
            pending = pending.withAudioEnabled();
        }
        recordingStartElapsedMs = SystemClock.elapsedRealtime();
        activeRecording = pending.start(ContextCompat.getMainExecutor(requireContext()), event -> {
            if (event instanceof VideoRecordEvent.Start) {
                updateModeButtons();
                mainHandler.post(timerTick);
            } else if (event instanceof VideoRecordEvent.Finalize finalizeEvent) {
                mainHandler.removeCallbacks(timerTick);
                activeRecording = null;
                updateModeButtons();
                if (finalizeEvent.hasError()) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.delete();
                    showCaptureError();
                } else {
                    deliverResult(Uri.fromFile(outFile), true);
                }
            }
        });
    }

    private void deliverResult(@NonNull Uri uri, boolean isVideo) {
        // A capture completing after state save would crash setFragmentResult/navigateUp.
        if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved()) {
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                //noinspection ResultOfMethodCallIgnored
                new File(uri.getPath()).delete();
            }
            return;
        }
        Bundle args = getArguments();
        String resultKey = args == null
                ? DEFAULT_RESULT_KEY
                : args.getString(ARG_RESULT_KEY, DEFAULT_RESULT_KEY);
        Bundle payload = new Bundle();
        payload.putString(EXTRA_MEDIA_URI, uri.toString());
        payload.putBoolean(EXTRA_IS_VIDEO, isVideo);
        getParentFragmentManager().setFragmentResult(resultKey, payload);
        try {
            NavHostFragment.findNavController(this).navigateUp();
        } catch (IllegalStateException noNavHost) {
            // Host without a NavController (e.g. bubble); the result was delivered.
        }
    }

    private void showCaptureError() {
        if (binding != null) {
            Snackbar.make(binding.getRoot(), R.string.camera_capture_failed, Snackbar.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onDestroyView() {
        cameraStartRequested = false;
        photoCaptureInFlight = false;
        mainHandler.removeCallbacks(timerTick);
        if (activeRecording != null) {
            activeRecording.stop();
            activeRecording = null;
        }
        if (cameraProvider != null) {
            cameraProvider.unbindAll();
            cameraProvider = null;
        }
        if (filterProcessor != null) {
            filterProcessor.release();
            filterProcessor = null;
        }
        if (captureExecutor != null) {
            captureExecutor.shutdown();
            captureExecutor = null;
        }
        binding = null;
        super.onDestroyView();
    }
}
