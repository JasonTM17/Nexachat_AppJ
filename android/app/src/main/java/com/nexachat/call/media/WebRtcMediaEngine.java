package com.nexachat.call.media;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import com.nexachat.call.core.CallMediaEngine;
import com.nexachat.call.core.CallMediaType;
import com.nexachat.call.core.CallSignal;
import com.nexachat.call.core.IceConfig;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.Camera1Enumerator;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraEnumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.AudioDeviceModule;
import org.webrtc.audio.JavaAudioDeviceModule;

/** WebRTC call engine. Native peer resources and callbacks use one serialized executor. */
public final class WebRtcMediaEngine implements CallMediaEngine {
    private static final String AUDIO_STREAM_ID = "nexachat-audio";
    private static final String AUDIO_TRACK_ID = "nexachat-audio-track";
    private static final String VIDEO_STREAM_ID = "nexachat-video";
    private static final String VIDEO_TRACK_ID = "nexachat-video-track";
    private static final int VIDEO_CAPTURE_WIDTH = 640;
    private static final int VIDEO_CAPTURE_HEIGHT = 480;
    private static final int VIDEO_CAPTURE_FPS = 24;
    /** Playout volume while another app only asked the call to duck. */
    private static final double DUCKED_REMOTE_VOLUME = 0.2;
    private static final Object FACTORY_LOCK = new Object();
    private static PeerConnectionFactory sharedFactory;
    // Codecs and call-local camera/render contexts share textures through this process-owned root.
    private static EglBase sharedVideoEglBase;
    @SuppressWarnings("unused")
    private static AudioDeviceModule sharedAudioDeviceModule;

    private final Context appContext;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService mediaExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexachat-webrtc");
        thread.setDaemon(true);
        return thread;
    });
    private final IceRecoveryWatchdog iceRecoveryWatchdog = new IceRecoveryWatchdog(mediaExecutor);
    private final AtomicLong generation = new AtomicLong();

    private volatile boolean muted;
    private volatile boolean speakerOn;
    private volatile boolean cameraOn;
    private volatile boolean focusMuted;
    private volatile Listener listener;
    private PeerConnection peerConnection;
    private AudioSource localAudioSource;
    private AudioTrack localAudioTrack;
    private CallMediaType activeMediaType = CallMediaType.AUDIO;
    private final Object eglLock = new Object();
    private volatile EglBase eglBase;
    private SurfaceTextureHelper surfaceTextureHelper;
    private VideoCapturer videoCapturer;
    private CameraEnumerator cameraDevices;
    private boolean frontFacingCamera = true;
    private boolean cameraSwitchInProgress;
    private VideoSource localVideoSource;
    private VideoTrack localVideoTrack;
    private VideoTrack remoteVideoTrack;
    private AudioTrack remoteAudioTrack;
    private long activeGeneration;
    private long failedGeneration = -1L;
    private boolean remoteDescriptionSet;
    private boolean connectedReported;
    private boolean audioModeCaptured;
    private int previousAudioMode;
    private boolean previousSpeakerphoneOn;
    private AudioDeviceInfo previousCommunicationDevice;
    private boolean audioFocusHeld;
    private AudioFocusRequest audioFocusRequest;
    private AudioManager.OnAudioFocusChangeListener legacyAudioFocusListener;
    private ScheduledFuture<?> connectTimeout;
    private final List<IceCandidate> pendingRemoteIce = new ArrayList<>();

    public WebRtcMediaEngine(Context context) {
        appContext = context.getApplicationContext();
        audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
    }

    @Override
    public void start(boolean isCaller, IceConfig iceConfig, Listener callListener) {
        start(isCaller, CallMediaType.AUDIO, iceConfig, callListener);
    }

    @Override
    public void start(boolean isCaller, CallMediaType mediaType,
                      IceConfig iceConfig, Listener callListener) {
        long callGeneration = generation.incrementAndGet();
        CallMediaType requestedMediaType = CallMediaType.orAudio(mediaType);
        mediaExecutor.execute(() -> {
            if (!isCurrent(callGeneration)) return;
            releasePeerResources();
            activeGeneration = callGeneration;
            activeMediaType = requestedMediaType;
            cameraOn = requestedMediaType == CallMediaType.VIDEO;
            frontFacingCamera = true;
            cameraSwitchInProgress = false;
            listener = callListener;
            failedGeneration = -1L;
            connectedReported = false;
            remoteDescriptionSet = false;
            focusMuted = false;
            pendingRemoteIce.clear();
            try {
                PeerConnectionFactory factory = getFactory();
                enterCommunicationMode(callGeneration);
                peerConnection = factory.createPeerConnection(
                        peerConfiguration(iceConfig), new PeerObserver(callGeneration));
                if (peerConnection == null) throw new IllegalStateException("Peer connection unavailable");

                MediaConstraints audioConstraints = new MediaConstraints();
                audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair(
                        "googEchoCancellation", "true"));
                audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair(
                        "googNoiseSuppression", "true"));
                audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair(
                        "googAutoGainControl", "true"));
                localAudioSource = factory.createAudioSource(audioConstraints);
                localAudioTrack = factory.createAudioTrack(AUDIO_TRACK_ID, localAudioSource);
                applyMicEnabled();
                peerConnection.addTrack(localAudioTrack, Collections.singletonList(AUDIO_STREAM_ID));
                if (activeMediaType == CallMediaType.VIDEO) {
                    setupLocalVideo(factory, callGeneration);
                }
                applySpeakerRoute();
                connectTimeout = mediaExecutor.schedule(() -> {
                    if (isActive(callGeneration) && !connectedReported) reportFailure(callGeneration);
                }, 35L, TimeUnit.SECONDS);
                if (isCaller) createDescription(callGeneration, true);
            } catch (RuntimeException | LinkageError exception) {
                reportFailure(callGeneration);
                releasePeerResources();
            }
        });
    }

    @Override
    public void onRemoteSdp(CallSignal.Sdp sdp) {
        if (sdp == null || sdp.getType() == null || sdp.getDescription() == null) return;
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (!isActive(callGeneration) || peerConnection == null) return;
            final SessionDescription remoteDescription;
            try {
                remoteDescription = new SessionDescription(
                        SessionDescription.Type.fromCanonicalForm(sdp.getType()), sdp.getDescription());
            } catch (RuntimeException exception) {
                reportFailure(callGeneration);
                return;
            }
            peerConnection.setRemoteDescription(new SdpObserver() {
                @Override public void onCreateSuccess(SessionDescription description) { }

                @Override public void onSetSuccess() {
                    mediaExecutor.execute(() -> {
                        if (!isActive(callGeneration)) return;
                        remoteDescriptionSet = true;
                        flushRemoteIce();
                        if (remoteDescription.type == SessionDescription.Type.OFFER) {
                            stopIncomingVideoForVoiceAnswer();
                            createDescription(callGeneration, false);
                        } else if (remoteDescription.type == SessionDescription.Type.ANSWER) {
                            stopCaptureIfPeerDeclinedVideo(callGeneration);
                        }
                    });
                }

                @Override public void onCreateFailure(String error) {
                    postFailure(callGeneration);
                }

                @Override public void onSetFailure(String error) {
                    postFailure(callGeneration);
                }
            }, remoteDescription);
        });
    }

    /**
     * Answering a video call as voice leaves the offer's video section in the answer as receive-only,
     * so the caller would keep streaming video that is never shown. Mark it inactive instead.
     * Runs on mediaExecutor; a failure here never fails the call.
     */
    private void stopIncomingVideoForVoiceAnswer() {
        if (peerConnection == null || activeMediaType == CallMediaType.VIDEO) return;
        try {
            for (RtpTransceiver transceiver : peerConnection.getTransceivers()) {
                if (transceiver.getMediaType() == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) {
                    transceiver.setDirection(RtpTransceiver.RtpTransceiverDirection.INACTIVE);
                }
            }
        } catch (RuntimeException ignored) {
            // Keep the audio call; the extra video stream is only wasted bandwidth.
        }
    }

    /**
     * Caller side of an answer-as-voice call: the answer carries the video section
     * as inactive, which leaves the negotiated transceiver direction INACTIVE. Without
     * reacting to that the caller would keep the capturer and preview running for the
     * whole call even though the peer never receives a single frame. Stop capturing
     * and surface the camera-unavailable event so the session drops the camera state.
     * Runs on mediaExecutor; inspection failures never fail the call.
     */
    private void stopCaptureIfPeerDeclinedVideo(long callGeneration) {
        if (activeMediaType != CallMediaType.VIDEO || !cameraOn) return;
        if (peerDeclinedVideo()) {
            stopCapture();
            markCameraUnavailable(callGeneration);
        }
    }

    /**
     * True when the applied remote description negotiated the video m-line
     * INACTIVE — the peer answered voice-only and no frame will ever be
     * received for the rest of this call. Inspection is best-effort: any
     * failure fails open to the pre-fix behavior rather than risking the call.
     */
    private boolean peerDeclinedVideo() {
        if (peerConnection == null) return false;
        try {
            for (RtpTransceiver transceiver : peerConnection.getTransceivers()) {
                if (transceiver.getMediaType() != MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) {
                    continue;
                }
                return transceiver.getCurrentDirection()
                        == RtpTransceiver.RtpTransceiverDirection.INACTIVE;
            }
        } catch (RuntimeException ignored) {
            // Direction inspection is best-effort; keep the call regardless.
        }
        return false;
    }

    @Override
    public void onRemoteIce(CallSignal.IceCandidate candidate) {
        if (candidate == null || candidate.getCandidate() == null) return;
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (!isActive(callGeneration) || peerConnection == null) return;
            Integer lineIndex = candidate.getSdpMLineIndex();
            IceCandidate iceCandidate = new IceCandidate(
                    candidate.getSdpMid(), lineIndex == null ? 0 : lineIndex, candidate.getCandidate());
            if (!remoteDescriptionSet) {
                pendingRemoteIce.add(iceCandidate);
            } else if (!peerConnection.addIceCandidate(iceCandidate)) {
                reportFailure(callGeneration);
            }
        });
    }

    @Override
    public void setMuted(boolean muted) {
        this.muted = muted;
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (isCurrent(callGeneration) && localAudioTrack != null) {
                applyMicEnabled();
            }
        });
    }

    @Override
    public void setSpeaker(boolean speakerOn) {
        this.speakerOn = speakerOn;
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (isCurrent(callGeneration) && audioModeCaptured) applySpeakerRoute();
        });
    }

    @Override
    public void setCameraEnabled(boolean enabled) {
        this.cameraOn = enabled;
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (!isActive(callGeneration)) return;
            if (enabled && (videoCapturer == null || peerDeclinedVideo())) {
                // No capturer exists (no camera device, permission or HAL loss),
                // or the peer answered voice-only and the video m-line is dead
                // for the rest of this call: nothing can ever reach the peer —
                // keep the engine honest instead of letting the session claim
                // "camera on". markCameraUnavailable resets cameraOn and
                // re-fires the event for the UI.
                markCameraUnavailable(callGeneration);
                return;
            }
            if (localVideoTrack != null) localVideoTrack.setEnabled(enabled);
            if (videoCapturer == null) return;
            if (enabled) {
                startCapture();
            } else {
                stopCapture();
            }
        });
    }

    @Override
    public void switchCamera() {
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (!isActive(callGeneration) || !cameraOn || cameraSwitchInProgress
                    || !(videoCapturer instanceof CameraVideoCapturer capturer)) {
                return;
            }
            try {
                String target = oppositeCameraName(cameraDevices, frontFacingCamera);
                if (target == null) return;
                cameraSwitchInProgress = true;
                capturer.switchCamera(new CameraVideoCapturer.CameraSwitchHandler() {
                    @Override public void onCameraSwitchDone(boolean isFrontCamera) {
                        mediaExecutor.execute(() -> {
                            if (!isActive(callGeneration)) return;
                            cameraSwitchInProgress = false;
                            frontFacingCamera = isFrontCamera;
                            publishLocalVideoTrack(callGeneration);
                        });
                    }

                    @Override public void onCameraSwitchError(String errorDescription) {
                        mediaExecutor.execute(() -> {
                            if (isActive(callGeneration)) cameraSwitchInProgress = false;
                        });
                    }
                }, target);
            } catch (RuntimeException switchFailure) {
                cameraSwitchInProgress = false;
                markCameraUnavailable(callGeneration);
            }
        });
    }

    static String oppositeCameraName(CameraEnumerator devices, boolean fromFrontCamera) {
        if (devices == null) return null;
        for (String name : devices.getDeviceNames()) {
            if (fromFrontCamera ? devices.isBackFacing(name) : devices.isFrontFacing(name)) return name;
        }
        return null;
    }

    @Override
    public Object videoEglContext() {
        synchronized (eglLock) {
            EglBase base = eglBase;
            return base == null ? null : base.getEglBaseContext();
        }
    }

    @Override
    public void replayVideoTracks() {
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (!isActive(callGeneration)) return;
            Listener current = listener;
            if (current == null) return;
            VideoTrack local = localVideoTrack;
            VideoTrack remote = remoteVideoTrack;
            boolean frontFacing = frontFacingCamera;
            postToMain(callGeneration, current, () -> {
                current.onLocalVideoTrack(local, frontFacing);
                current.onRemoteVideoTrack(remote);
            });
        });
    }

    @Override
    public void restartIce() {
        long callGeneration = generation.get();
        mediaExecutor.execute(() -> {
            if (!isActive(callGeneration) || peerConnection == null) return;
            MediaConstraints constraints = new MediaConstraints();
            constraints.mandatory.add(new MediaConstraints.KeyValuePair("IceRestart", "true"));
            SdpObserver observer = new SdpObserver() {
                @Override public void onCreateSuccess(SessionDescription description) {
                    mediaExecutor.execute(() -> {
                        if (!isActive(callGeneration) || peerConnection == null) return;
                        peerConnection.setLocalDescription(new SdpObserver() {
                            @Override public void onCreateSuccess(SessionDescription ignored) { }

                            @Override public void onSetSuccess() {
                                if (!isActive(callGeneration)) return;
                                Listener current = listener;
                                if (current != null) {
                                    postToMain(callGeneration, current, () -> current.onLocalSdp(
                                            new CallSignal.Sdp(
                                                    description.type.canonicalForm(), description.description)));
                                }
                            }

                            @Override public void onCreateFailure(String error) {
                                postFailure(callGeneration);
                            }

                            @Override public void onSetFailure(String error) {
                                postFailure(callGeneration);
                            }
                        }, description);
                    });
                }

                @Override public void onSetSuccess() { }

                @Override public void onCreateFailure(String error) {
                    postFailure(callGeneration);
                }

                @Override public void onSetFailure(String error) {
                    postFailure(callGeneration);
                }
            };
            peerConnection.createOffer(observer, constraints);
        });
    }

    @Override
    public void stop() {
        long callGeneration = generation.incrementAndGet();
        try {
            mediaExecutor.execute(() -> {
                if (callGeneration != generation.get()) return;
                activeGeneration = callGeneration;
                listener = null;
                releasePeerResources();
            });
        } catch (RuntimeException ignored) {
            // The process is shutting down; all native resources are owned by this process.
        }
    }

    /** Runs on mediaExecutor. Camera absence never fails the call: remote video still renders. */
    private void setupLocalVideo(PeerConnectionFactory factory, long callGeneration) {
        EglBase codecEglBase = sharedVideoEglBase;
        EglBase created = EglBase.create(codecEglBase == null ? null : codecEglBase.getEglBaseContext());
        synchronized (eglLock) {
            eglBase = created;
        }
        videoCapturer = createCameraCapturer(callGeneration);
        if (videoCapturer == null) {
            peerConnection.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    new RtpTransceiver.RtpTransceiverInit(
                            RtpTransceiver.RtpTransceiverDirection.RECV_ONLY));
            markCameraUnavailable(callGeneration);
            return;
        }
        surfaceTextureHelper = SurfaceTextureHelper.create(
                "nexachat-capture", eglBase.getEglBaseContext());
        localVideoSource = factory.createVideoSource(videoCapturer.isScreencast());
        videoCapturer.initialize(
                surfaceTextureHelper, appContext, localVideoSource.getCapturerObserver());
        localVideoTrack = factory.createVideoTrack(VIDEO_TRACK_ID, localVideoSource);
        localVideoTrack.setEnabled(cameraOn);
        peerConnection.addTrack(localVideoTrack, Collections.singletonList(VIDEO_STREAM_ID));
        if (cameraOn) startCapture();
        publishLocalVideoTrack(callGeneration);
    }

    /** Runs on mediaExecutor after a track is created or its camera changes. */
    private void publishLocalVideoTrack(long callGeneration) {
        Listener current = listener;
        if (current != null) {
            VideoTrack track = localVideoTrack;
            boolean frontFacing = frontFacingCamera;
            postToMain(callGeneration, current, () -> current.onLocalVideoTrack(track, frontFacing));
        }
    }

    /** Runs on mediaExecutor. Prefers Camera2, then the front camera. */
    private VideoCapturer createCameraCapturer(long callGeneration) {
        CameraEnumerator enumerator;
        try {
            enumerator = new Camera2Enumerator(appContext);
        } catch (RuntimeException | LinkageError unsupported) {
            enumerator = new Camera1Enumerator(false);
        }
        CameraEnumerator devices = enumerator;
        CameraVideoCapturer.CameraEventsHandler eventsHandler =
                new CameraVideoCapturer.CameraEventsHandler() {
                    @Override public void onCameraError(String errorDescription) {
                        mediaExecutor.execute(() -> {
                            if (!isActive(callGeneration)) return;
                            markCameraUnavailable(callGeneration);
                        });
                    }

                    @Override public void onCameraDisconnected() {
                        mediaExecutor.execute(() -> {
                            if (!isActive(callGeneration)) return;
                            markCameraUnavailable(callGeneration);
                        });
                    }

                    @Override public void onCameraFreezed(String errorDescription) { }
                    @Override public void onCameraOpening(String cameraName) { }
                    @Override public void onFirstFrameAvailable() { }
                    @Override public void onCameraClosed() { }
                };
        try {
            String[] names = devices.getDeviceNames();
            for (String name : names) {
                if (devices.isFrontFacing(name)) {
                    VideoCapturer capturer = devices.createCapturer(name, eventsHandler);
                    if (capturer != null) {
                        cameraDevices = devices;
                        return capturer;
                    }
                }
            }
            for (String name : names) {
                boolean frontFacing = devices.isFrontFacing(name);
                VideoCapturer capturer = devices.createCapturer(name, eventsHandler);
                if (capturer != null) {
                    cameraDevices = devices;
                    frontFacingCamera = frontFacing;
                    return capturer;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A broken camera HAL leaves the call voice-only.
        }
        return null;
    }

    /** Runs on mediaExecutor. */
    private void startCapture() {
        if (videoCapturer == null) return;
        long callGeneration = generation.get();
        try {
            videoCapturer.startCapture(
                    VIDEO_CAPTURE_WIDTH, VIDEO_CAPTURE_HEIGHT, VIDEO_CAPTURE_FPS);
        } catch (RuntimeException captureFailure) {
            markCameraUnavailable(callGeneration);
        }
    }

    /** Runs on mediaExecutor: turns the camera off and tells the session it is gone. */
    private void markCameraUnavailable(long callGeneration) {
        cameraOn = false;
        if (localVideoTrack != null) localVideoTrack.setEnabled(false);
        Listener current = listener;
        if (current != null) postToMain(callGeneration, current, current::onCameraUnavailable);
    }

    /** Runs on mediaExecutor. */
    private void stopCapture() {
        if (videoCapturer == null) return;
        try {
            videoCapturer.stopCapture();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // The capture session may already be gone.
        }
    }

    private PeerConnectionFactory getFactory() {
        synchronized (FACTORY_LOCK) {
            if (sharedFactory != null) return sharedFactory;
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                    .builder(appContext)
                    .createInitializationOptions());
            JavaAudioDeviceModule audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
                    .setUseHardwareAcousticEchoCanceler(true)
                    .setUseHardwareNoiseSuppressor(true)
                    .createAudioDeviceModule();
            EglBase codecEglBase = null;
            try {
                try {
                    codecEglBase = EglBase.create();
                } catch (RuntimeException unavailable) {
                    // Keep audio and byte-buffer codecs available if shared EGL cannot initialize.
                }
                EglBase.Context codecContext = codecEglBase == null
                        ? null : codecEglBase.getEglBaseContext();
                PeerConnectionFactory factory = PeerConnectionFactory.builder()
                        .setAudioDeviceModule(audioDeviceModule)
                        .setVideoEncoderFactory(new DefaultVideoEncoderFactory(codecContext, false, false))
                        // Decode to buffers so renderer and luma inspection do not hold codec textures.
                        .setVideoDecoderFactory(new DefaultVideoDecoderFactory(null))
                        .createPeerConnectionFactory();
                if (factory == null) throw new IllegalStateException("WebRTC factory unavailable");
                sharedVideoEglBase = codecEglBase;
                sharedAudioDeviceModule = audioDeviceModule;
                sharedFactory = factory;
                return factory;
            } finally {
                if (sharedFactory == null) {
                    audioDeviceModule.release();
                    if (codecEglBase != null) codecEglBase.release();
                }
            }
        }
    }

    static PeerConnection.RTCConfiguration peerConfiguration(IceConfig iceConfig) {
        PeerConnection.RTCConfiguration configuration = new PeerConnection.RTCConfiguration(toRtcIceServers(iceConfig));
        configuration.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        // Either peer may acquire a new network while the original offerer stays connected.
        configuration.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        return configuration;
    }

    private static List<PeerConnection.IceServer> toRtcIceServers(IceConfig config) {
        List<PeerConnection.IceServer> result = new ArrayList<>();
        if (config == null) return result;
        for (IceConfig.IceServer server : config.getIceServers()) {
            for (String url : server.getUrls()) {
                if (url == null || url.trim().isEmpty()) continue;
                PeerConnection.IceServer.Builder builder = PeerConnection.IceServer.builder(url);
                if (server.getUsername() != null) builder.setUsername(server.getUsername());
                if (server.getCredential() != null) builder.setPassword(server.getCredential());
                result.add(builder.createIceServer());
            }
        }
        return result;
    }

    private void createDescription(long callGeneration, boolean offer) {
        if (!isActive(callGeneration) || peerConnection == null) return;
        MediaConstraints constraints = new MediaConstraints();
        SdpObserver observer = new SdpObserver() {
            @Override public void onCreateSuccess(SessionDescription description) {
                mediaExecutor.execute(() -> {
                    if (!isActive(callGeneration) || peerConnection == null) return;
                    peerConnection.setLocalDescription(new SdpObserver() {
                        @Override public void onCreateSuccess(SessionDescription ignored) { }

                        @Override public void onSetSuccess() {
                            if (!isActive(callGeneration)) return;
                            Listener current = listener;
                            if (current != null) {
                                postToMain(callGeneration, current, () -> current.onLocalSdp(
                                        new CallSignal.Sdp(
                                                description.type.canonicalForm(), description.description)));
                            }
                        }

                        @Override public void onCreateFailure(String error) {
                            postFailure(callGeneration);
                        }

                        @Override public void onSetFailure(String error) {
                            postFailure(callGeneration);
                        }
                    }, description);
                });
            }

            @Override public void onSetSuccess() { }

            @Override public void onCreateFailure(String error) {
                postFailure(callGeneration);
            }

            @Override public void onSetFailure(String error) {
                postFailure(callGeneration);
            }
        };
        if (offer) peerConnection.createOffer(observer, constraints);
        else peerConnection.createAnswer(observer, constraints);
    }

    private void flushRemoteIce() {
        if (peerConnection == null) return;
        for (IceCandidate candidate : pendingRemoteIce) {
            if (!peerConnection.addIceCandidate(candidate)) reportFailure(activeGeneration);
        }
        pendingRemoteIce.clear();
    }

    @SuppressWarnings("deprecation")
    private void enterCommunicationMode(long callGeneration) {
        if (audioManager == null || audioModeCaptured) return;
        previousAudioMode = audioManager.getMode();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            previousCommunicationDevice = audioManager.getCommunicationDevice();
        } else {
            previousSpeakerphoneOn = audioManager.isSpeakerphoneOn();
        }
        audioModeCaptured = true;
        audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        // A call lasts minutes, so the request is a plain GAIN — GAIN_TRANSIENT would
        // let the system hand the audio back the moment another app plays a sound.
        // Both branches share one listener that mutes, ducks, or restores; a focus
        // change never fails the call.
        AudioManager.OnAudioFocusChangeListener focusListener =
                change -> handleAudioFocusChange(callGeneration, change);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
            audioFocusHeld = audioManager.requestAudioFocus(audioFocusRequest)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } else {
            legacyAudioFocusListener = focusListener;
            audioFocusHeld = audioManager.requestAudioFocus(legacyAudioFocusListener,
                    AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
    }

    /**
     * Focus callbacks arrive off the media thread; apply them on {@code mediaExecutor}
     * with a generation guard like every other engine state change. Delivered after
     * the session ended, they are ignored rather than failing the engine.
     */
    private void handleAudioFocusChange(long callGeneration, int focusChange) {
        try {
            mediaExecutor.execute(() -> {
                if (!isActive(callGeneration)) return;
                applyAudioFocusAction(CallAudioFocusPolicy.onFocusChange(focusChange));
            });
        } catch (RuntimeException ignored) {
            // Executor is shutting down with the application process.
        }
    }

    /** Runs on mediaExecutor. */
    private void applyAudioFocusAction(CallAudioFocusPolicy.FocusAction action) {
        switch (action) {
            case MUTE_MIC:
                focusMuted = true;
                applyMicEnabled();
                break;
            case RESTORE_AUDIO:
                focusMuted = false;
                applyMicEnabled();
                setRemoteDuckVolume(1.0);
                break;
            case DUCK:
                setRemoteDuckVolume(DUCKED_REMOTE_VOLUME);
                break;
            case NONE:
                break;
        }
    }

    /** Runs on mediaExecutor: the mic stays off while either the user or a focus loss muted it. */
    private void applyMicEnabled() {
        if (localAudioTrack != null) localAudioTrack.setEnabled(!muted && !focusMuted);
    }

    /** Runs on mediaExecutor: ducking only lowers the received audio, never the mic. */
    private void setRemoteDuckVolume(double volume) {
        AudioTrack remote = remoteAudioTrack;
        if (remote == null) return;
        try {
            remote.setVolume(volume);
        } catch (RuntimeException ignored) {
            // Ducking is best effort; the call continues at the previous volume.
        }
    }

    private void applySpeakerRoute() {
        if (audioManager == null) return;
        CallAudioRoutePolicy.Route route = CallAudioRoutePolicy.routeFor(speakerOn);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (route == CallAudioRoutePolicy.Route.SPEAKER) {
                for (AudioDeviceInfo device : audioManager.getAvailableCommunicationDevices()) {
                    if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        audioManager.setCommunicationDevice(device);
                        return;
                    }
                }
            } else {
                // Release explicit speaker override so Android routes to connected
                // Bluetooth/USB/wired headsets automatically, falling back to earpiece.
                audioManager.clearCommunicationDevice();
            }
        } else {
            setLegacySpeakerRoute(route == CallAudioRoutePolicy.Route.SPEAKER);
        }
    }

    @SuppressWarnings("deprecation")
    private void setLegacySpeakerRoute(boolean enabled) {
        audioManager.setSpeakerphoneOn(enabled);
    }

    @SuppressWarnings("deprecation")
    private void restoreAudioMode() {
        if (audioManager == null || !audioModeCaptured) return;
        try {
            if (audioFocusHeld) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                    audioManager.abandonAudioFocusRequest(audioFocusRequest);
                } else {
                    audioManager.abandonAudioFocus(legacyAudioFocusListener);
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    if (previousCommunicationDevice == null) {
                        audioManager.clearCommunicationDevice();
                    } else {
                        audioManager.setCommunicationDevice(previousCommunicationDevice);
                    }
                } catch (RuntimeException ignored) {
                    // Previous headset may have disconnected mid-call; still clear route and restore audio mode.
                    try {
                        audioManager.clearCommunicationDevice();
                    } catch (RuntimeException ignoredClear) { }
                } finally {
                    previousCommunicationDevice = null;
                }
            } else {
                restoreLegacySpeakerRoute();
            }
            audioManager.setMode(previousAudioMode);
        } catch (RuntimeException ignored) {
            // Audio routing may already have been reclaimed by the system.
        } finally {
            audioFocusHeld = false;
            audioFocusRequest = null;
            legacyAudioFocusListener = null;
            audioModeCaptured = false;
        }
    }

    @SuppressWarnings("deprecation")
    private void restoreLegacySpeakerRoute() {
        audioManager.setSpeakerphoneOn(previousSpeakerphoneOn);
    }

    private void releasePeerResources() {
        iceRecoveryWatchdog.cancel();
        if (connectTimeout != null) connectTimeout.cancel(false);
        connectTimeout = null;
        if (peerConnection != null) {
            try {
                peerConnection.close();
                peerConnection.dispose();
            } catch (RuntimeException ignored) {
                // Continue disposing tracks and restoring the system audio route.
            }
            peerConnection = null;
        }
        if (localAudioTrack != null) {
            localAudioTrack.dispose();
            localAudioTrack = null;
        }
        if (localAudioSource != null) {
            localAudioSource.dispose();
            localAudioSource = null;
        }
        if (localVideoTrack != null) {
            localVideoTrack.dispose();
            localVideoTrack = null;
        }
        remoteVideoTrack = null;
        remoteAudioTrack = null;
        if (videoCapturer != null) {
            try {
                videoCapturer.stopCapture();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ignored) {
                // Capture may already have been released with the camera.
            }
            try {
                videoCapturer.dispose();
            } catch (RuntimeException ignored) {
                // Keep releasing the remaining video resources.
            }
            videoCapturer = null;
        }
        cameraDevices = null;
        if (localVideoSource != null) {
            localVideoSource.dispose();
            localVideoSource = null;
        }
        if (surfaceTextureHelper != null) {
            surfaceTextureHelper.dispose();
            surfaceTextureHelper = null;
        }
        EglBase oldEgl;
        synchronized (eglLock) {
            oldEgl = eglBase;
            eglBase = null;
        }
        if (oldEgl != null) {
            oldEgl.release();
        }
        activeMediaType = CallMediaType.AUDIO;
        cameraOn = false;
        pendingRemoteIce.clear();
        remoteDescriptionSet = false;
        restoreAudioMode();
    }

    private void reportFailure(long callGeneration) {
        if (!isCurrent(callGeneration) || failedGeneration == callGeneration) return;
        failedGeneration = callGeneration;
        if (connectTimeout != null) {
            connectTimeout.cancel(false);
            connectTimeout = null;
        }
        Listener current = listener;
        if (current != null) {
            postToMain(callGeneration, current, () -> current.onFailed("WebRTC call failed"));
        }
    }

    private void postFailure(long callGeneration) {
        try {
            mediaExecutor.execute(() -> reportFailure(callGeneration));
        } catch (RuntimeException ignored) {
            // A late native callback after process shutdown has no live UI to notify.
        }
    }

    private void reportConnected(long callGeneration) {
        if (!isActive(callGeneration) || connectedReported) return;
        connectedReported = true;
        if (connectTimeout != null) {
            connectTimeout.cancel(false);
            connectTimeout = null;
        }
        Listener current = listener;
        if (current != null) postToMain(callGeneration, current, current::onConnected);
    }

    private void postToMain(long callGeneration, Listener target, Runnable callback) {
        mainHandler.post(() -> {
            if (generation.get() == callGeneration && listener == target) callback.run();
        });
    }

    private boolean isCurrent(long callGeneration) {
        return generation.get() == callGeneration;
    }

    private boolean isActive(long callGeneration) {
        return isCurrent(callGeneration) && activeGeneration == callGeneration;
    }

    private final class PeerObserver implements PeerConnection.Observer {
        private final long callGeneration;

        private PeerObserver(long callGeneration) {
            this.callGeneration = callGeneration;
        }

        @Override public void onSignalingChange(PeerConnection.SignalingState state) { }

        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            try {
                mediaExecutor.execute(() -> {
                    if (!isActive(callGeneration)) return;
                    iceRecoveryWatchdog.onState(state, connectedReported,
                            () -> reportConnected(callGeneration), () -> {
                                if (isActive(callGeneration)) reportFailure(callGeneration);
                            });
                });
            } catch (RuntimeException ignored) {
                // Executor is shutting down with the application process.
            }
        }

        @Override public void onIceConnectionReceivingChange(boolean receiving) { }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) { }

        @Override public void onIceCandidate(IceCandidate candidate) {
            if (candidate == null) return;
            CallSignal.IceCandidate converted = new CallSignal.IceCandidate(
                    candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp);
            Listener current = listener;
            if (current != null) {
                postToMain(callGeneration, current, () -> current.onLocalIce(converted));
            }
        }

        @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) { }

        @Override public void onAddStream(org.webrtc.MediaStream stream) { }

        @Override public void onRemoveStream(org.webrtc.MediaStream stream) { }

        @Override public void onTrack(RtpTransceiver transceiver) {
            if (transceiver == null || transceiver.getReceiver() == null) return;
            MediaStreamTrack track = transceiver.getReceiver().track();
            if (track instanceof AudioTrack) {
                track.setEnabled(true);
                try {
                    mediaExecutor.execute(() -> {
                        if (!isActive(callGeneration)) return;
                        remoteAudioTrack = (AudioTrack) track;
                    });
                } catch (RuntimeException ignored) {
                    // Executor is shutting down with the application process.
                }
            } else if (track instanceof VideoTrack) {
                track.setEnabled(true);
                try {
                    mediaExecutor.execute(() -> {
                        if (!isActive(callGeneration)) return;
                        remoteVideoTrack = (VideoTrack) track;
                        Listener current = listener;
                        if (current != null) {
                            postToMain(callGeneration, current,
                                    () -> current.onRemoteVideoTrack(track));
                        }
                    });
                } catch (RuntimeException ignored) {
                    // Executor is shutting down with the application process.
                }
            }
        }

        @Override public void onDataChannel(org.webrtc.DataChannel dataChannel) { }

        @Override public void onRenegotiationNeeded() { }
    }
}
