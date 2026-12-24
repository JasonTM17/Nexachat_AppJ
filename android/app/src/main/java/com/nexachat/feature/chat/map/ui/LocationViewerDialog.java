package com.nexachat.feature.chat.map.ui;


import com.nexachat.feature.chat.map.model.LocationPrivacyRules;
import com.nexachat.feature.chat.map.model.MapTileConfiguration;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.widget.Toast;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.nexachat.R;
import com.nexachat.databinding.DialogLocationViewerBinding;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.model.SharedContentUi;
import com.nexachat.feature.chat.live.model.LiveLocationRules;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
import com.nexachat.feature.chat.live.service.LiveLocationTracker;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import org.osmdroid.events.MapListener;
import org.osmdroid.events.ScrollEvent;
import org.osmdroid.events.ZoomEvent;
import org.osmdroid.tileprovider.tilesource.TileSourceFactory;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.views.overlay.Marker;

/**
 * Interactive in-app map viewer for shared locations and moving live-location
 * markers. Fetches map tiles directly from OpenStreetMap using the app
 * User-Agent and never calls the server geocoder, keeping E2EE coordinates off
 * NexaChat's servers. Keeps external {@code geo:} launch as an explicit secondary
 * action.
 */
@AndroidEntryPoint
public final class LocationViewerDialog extends NexaBottomSheetFragment {

    public static final String TAG = "location_viewer";

    private static final String ARG_CONVERSATION_ID = "conversation_id";
    private static final String ARG_HAS_STATIC = "has_static";
    private static final String ARG_LAT = "lat";
    private static final String ARG_LON = "lon";
    private static final String ARG_LABEL = "label";
    private static final String ARG_LIVE_MODE = "live_mode";
    private static final String ARG_E2EE = "e2ee";
    private static final int STREET_ZOOM = 16;
    private static final long RECENTER_ANIM_MS = 280L;
    private static final int STATIC_PIN_COLOR = 0xFFD93025;
    private static final int LIVE_PIN_COLOR = 0xFF1A73E8;

    @Inject public LiveLocationTracker liveLocationTracker;
    @Inject public LiveLocationSender liveLocationSender;

    private final CompositeDisposable disposables = new CompositeDisposable();
    private final Map<String, Marker> liveMarkers = new HashMap<>();
    private DialogLocationViewerBinding binding;
    @Nullable private String conversationId;
    private boolean hasStatic;
    private boolean liveMode;
    private double staticLat;
    private double staticLon;
    @Nullable private String staticLabel;
    @Nullable private SharedContent.Location externalTarget;
    private boolean centeredOnLive;
    private boolean endToEndEncrypted;
    private boolean mapEnabled;

    @NonNull
    public static LocationViewerDialog newInstance(
            @NonNull SharedContent.Location location,
            @Nullable String conversationId) {
        return newInstance(location, conversationId, false);
    }

    @NonNull
    public static LocationViewerDialog newInstance(
            @NonNull SharedContent.Location location,
            @Nullable String conversationId,
            boolean endToEndEncrypted) {
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putBoolean(ARG_HAS_STATIC, true);
        args.putDouble(ARG_LAT, location.getLatitude());
        args.putDouble(ARG_LON, location.getLongitude());
        args.putString(ARG_LABEL, location.getLabel());
        args.putBoolean(ARG_LIVE_MODE, false);
        args.putBoolean(ARG_E2EE, endToEndEncrypted);
        LocationViewerDialog dialog = new LocationViewerDialog();
        dialog.setArguments(args);
        return dialog;
    }

    @NonNull
    public static LocationViewerDialog newLiveInstance(@NonNull String conversationId) {
        return newLiveInstance(conversationId, false);
    }

    @NonNull
    public static LocationViewerDialog newLiveInstance(
            @NonNull String conversationId, boolean endToEndEncrypted) {
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putBoolean(ARG_HAS_STATIC, false);
        args.putBoolean(ARG_LIVE_MODE, true);
        args.putBoolean(ARG_E2EE, endToEndEncrypted);
        LocationViewerDialog dialog = new LocationViewerDialog();
        dialog.setArguments(args);
        return dialog;
    }

    @Override
    protected void configureSheet(@NonNull BottomSheetDialog dialog) {
        super.configureSheet(dialog);
        // Prevent vertical map pans or pinch-to-zoom from dragging the sheet closed.
        dialog.getBehavior().setDraggable(false);
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        // MapView reads osmdroid Configuration while inflating, so configure it here lazily.
        MapTileConfiguration.ensureConfigured(requireContext().getApplicationContext());
        binding = DialogLocationViewerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applySheetInsets(view);
        Bundle args = getArguments();
        conversationId = args == null ? null : args.getString(ARG_CONVERSATION_ID);
        hasStatic = args != null && args.getBoolean(ARG_HAS_STATIC, false);
        liveMode = args != null && args.getBoolean(ARG_LIVE_MODE, false);
        staticLat = args == null ? 0.0 : args.getDouble(ARG_LAT, 0.0);
        staticLon = args == null ? 0.0 : args.getDouble(ARG_LON, 0.0);
        staticLabel = args == null ? null : args.getString(ARG_LABEL);
        endToEndEncrypted = args != null && args.getBoolean(ARG_E2EE, false);
        mapEnabled = LocationPrivacyRules.shouldLoadNetworkTiles(endToEndEncrypted);
        if (mapEnabled) {
            binding.viewerMap.setTileSource(TileSourceFactory.MAPNIK);
            MapViewUxHelper.configureInteractive(binding.viewerMap);
            binding.viewerMap.getController().setZoom((double) STREET_ZOOM);
            binding.viewerMap.setMapListener(new MapListener() {
                @Override
                public boolean onScroll(ScrollEvent event) {
                    return false;
                }

                @Override
                public boolean onZoom(ZoomEvent event) {
                    if (binding != null) {
                        MapViewUxHelper.syncZoomButtons(
                                binding.viewerMap, binding.viewerZoomIn, binding.viewerZoomOut);
                    }
                    return false;
                }
            });
            binding.viewerMapControls.setVisibility(View.VISIBLE);
            binding.viewerZoomIn.setOnClickListener(ignored -> {
                if (binding != null) {
                    binding.viewerMap.getController().zoomIn();
                    MapViewUxHelper.syncZoomButtons(
                            binding.viewerMap, binding.viewerZoomIn, binding.viewerZoomOut);
                }
            });
            binding.viewerZoomOut.setOnClickListener(ignored -> {
                if (binding != null) {
                    binding.viewerMap.getController().zoomOut();
                    MapViewUxHelper.syncZoomButtons(
                            binding.viewerMap, binding.viewerZoomIn, binding.viewerZoomOut);
                }
            });
            binding.viewerRecenter.setOnClickListener(ignored -> recenterOnTarget());
            MapViewUxHelper.syncZoomButtons(
                    binding.viewerMap, binding.viewerZoomIn, binding.viewerZoomOut);
        } else {
            binding.viewerMap.setUseDataConnection(false);
            binding.viewerMap.setMultiTouchControls(false);
            binding.viewerMap.setClickable(false);
            binding.viewerMapControls.setVisibility(View.GONE);
            View mapContainer = binding.viewerMap.getParent() instanceof View parent
                    ? parent
                    : binding.viewerMap;
            mapContainer.setVisibility(View.GONE);
        }

        if (hasStatic) {
            SharedContent.Location location = new SharedContent.Location(
                    staticLat, staticLon, staticLabel);
            externalTarget = location;
            String title = location.getLabel() != null
                    ? location.getLabel()
                    : getString(R.string.shared_location_title);
            binding.viewerTitle.setText(title);
            binding.viewerDetails.setText(SharedContent.coordinates(location));
            if (mapEnabled) {
                placeStaticMarker(location, title);
                GeoPoint target = new GeoPoint(staticLat, staticLon);
                binding.viewerMap.getController().setCenter(target);
                binding.viewerMap.post(() -> {
                    if (binding != null && mapEnabled) {
                        binding.viewerMap.getController().setCenter(target);
                        MapViewUxHelper.syncZoomButtons(
                                binding.viewerMap, binding.viewerZoomIn, binding.viewerZoomOut);
                        binding.viewerMap.invalidate();
                    }
                });
            }
        } else {
            binding.viewerTitle.setText(R.string.live_location_channel);
            binding.viewerDetails.setText(R.string.viewer_live_waiting);
        }

        binding.viewerOpenExternal.setOnClickListener(ignored -> {
            if (isAdded() && externalTarget != null) {
                SharedContentUi.openMap(requireContext(), externalTarget);
            }
        });
        binding.viewerCopyCoords.setOnClickListener(ignored -> copyCoordinates());
        binding.viewerHeaderClose.setOnClickListener(ignored -> dismiss());
        binding.viewerClose.setOnClickListener(ignored -> dismiss());
        binding.viewerCopyCoords.setEnabled(externalTarget != null);

        if (conversationId != null && !conversationId.isBlank()) {
            observeLiveSessions();
        }
    }

    private void placeStaticMarker(
            @NonNull SharedContent.Location location,
            @NonNull String title) {
        Marker marker = new Marker(binding.viewerMap);
        marker.setPosition(new GeoPoint(location.getLatitude(), location.getLongitude()));
        marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM);
        marker.setTitle(title);
        marker.setSnippet(SharedContent.coordinates(location));
        Drawable icon = tintedPin(STATIC_PIN_COLOR);
        if (icon != null) {
            marker.setIcon(icon);
        }
        binding.viewerMap.getOverlays().add(marker);
    }

    private void observeLiveSessions() {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        disposables.add(liveLocationTracker.observe(conversationId)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ignored -> renderLiveSessions(), ignored -> { }));
        disposables.add(Flowable.interval(0L, 1L, TimeUnit.SECONDS,
                        AndroidSchedulers.mainThread())
                .subscribe(ignored -> renderLiveSessions(), ignored -> { }));
    }

    private void renderLiveSessions() {
        if (binding == null || conversationId == null || conversationId.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        List<LiveLocationTracker.LiveSession> active = collectActiveSessions(now);
        Set<String> activeIds = new HashSet<>();
        boolean mapDirty = false;

        for (LiveLocationTracker.LiveSession session : active) {
            activeIds.add(session.sessionId());
            if (!mapEnabled) {
                continue;
            }
            Marker marker = liveMarkers.get(session.sessionId());
            if (marker == null) {
                marker = new Marker(binding.viewerMap);
                marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM);
                Drawable icon = tintedPin(LIVE_PIN_COLOR);
                if (icon != null) {
                    marker.setIcon(icon);
                }
                liveMarkers.put(session.sessionId(), marker);
                binding.viewerMap.getOverlays().add(marker);
                mapDirty = true;
            }
            GeoPoint nextPoint = new GeoPoint(session.lat(), session.lon());
            if (!nextPoint.equals(marker.getPosition())) {
                marker.setPosition(nextPoint);
                mapDirty = true;
            }
            String remaining = LiveLocationRules.formatRemaining(session.remainingSeconds(now));
            marker.setTitle(getString(R.string.live_location_channel));
            marker.setSnippet(getString(R.string.viewer_live_active, remaining));
        }

        List<String> ended = new ArrayList<>();
        for (Map.Entry<String, Marker> entry : liveMarkers.entrySet()) {
            if (!activeIds.contains(entry.getKey())) {
                if (mapEnabled) {
                    entry.getValue().remove(binding.viewerMap);
                    mapDirty = true;
                }
                ended.add(entry.getKey());
            }
        }
        for (String id : ended) {
            liveMarkers.remove(id);
        }

        if (!active.isEmpty()) {
            LiveLocationTracker.LiveSession primary = active.get(0);
            long maxRemaining = 0L;
            for (LiveLocationTracker.LiveSession session : active) {
                maxRemaining = Math.max(maxRemaining, session.remainingSeconds(now));
            }
            binding.viewerSubtitle.setVisibility(View.VISIBLE);
            binding.viewerSubtitle.setText(getString(
                    R.string.viewer_live_active,
                    LiveLocationRules.formatRemaining(maxRemaining)));
            if (liveMode) {
                externalTarget = new SharedContent.Location(
                        primary.lat(), primary.lon(), getString(R.string.live_location_channel));
                binding.viewerDetails.setText(SharedContent.coordinates(externalTarget));
                if (mapEnabled && !centeredOnLive) {
                    binding.viewerMap.getController().setCenter(
                            new GeoPoint(primary.lat(), primary.lon()));
                    centeredOnLive = true;
                }
            }
        } else if (liveMode) {
            binding.viewerSubtitle.setVisibility(View.VISIBLE);
            binding.viewerSubtitle.setText(R.string.viewer_live_ended);
        } else {
            binding.viewerSubtitle.setVisibility(View.GONE);
        }

        binding.viewerOpenExternal.setEnabled(externalTarget != null);
        binding.viewerCopyCoords.setEnabled(externalTarget != null);
        binding.viewerRecenter.setEnabled(externalTarget != null);
        if (mapEnabled && mapDirty) {
            binding.viewerMap.invalidate();
        }
    }

    private void copyCoordinates() {
        if (!isAdded() || externalTarget == null) {
            return;
        }
        String coords = SharedContent.coordinates(externalTarget);
        ClipboardManager clipboard = (ClipboardManager) requireContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.shared_location_title), coords));
            Toast.makeText(requireContext(), R.string.viewer_coordinates_copied,
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void recenterOnTarget() {
        if (binding == null || !mapEnabled || externalTarget == null) {
            return;
        }
        GeoPoint target = new GeoPoint(
                externalTarget.getLatitude(), externalTarget.getLongitude());
        double zoom = Math.max(binding.viewerMap.getZoomLevelDouble(), (double) STREET_ZOOM);
        binding.viewerMap.getController().animateTo(target, zoom, RECENTER_ANIM_MS);
        MapViewUxHelper.syncZoomButtons(
                binding.viewerMap, binding.viewerZoomIn, binding.viewerZoomOut);
    }

    @NonNull
    private List<LiveLocationTracker.LiveSession> collectActiveSessions(long now) {
        List<LiveLocationTracker.LiveSession> active = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        if (conversationId != null) {
            for (LiveLocationTracker.LiveSession session
                    : liveLocationTracker.current(conversationId)) {
                if (!LiveLocationRules.endsSession(session.status())
                        && session.remainingSeconds(now) > 0L
                        && seenIds.add(session.sessionId())) {
                    active.add(session);
                }
            }
        }
        LiveLocationSender.Share selfShare = liveLocationSender.current();
        if (selfShare.isSharing()
                && conversationId != null
                && conversationId.equals(selfShare.conversationId())
                && selfShare.sessionId() != null
                && selfShare.remainingSeconds(now) > 0L
                && seenIds.add(selfShare.sessionId())) {
            active.add(new LiveLocationTracker.LiveSession(
                    selfShare.sessionId(),
                    "self",
                    selfShare.lat(),
                    selfShare.lon(),
                    selfShare.expiresAtEpochMillis(),
                    "ACTIVE"));
        }
        return active;
    }

    @Nullable
    private Drawable tintedPin(int color) {
        if (!isAdded()) {
            return null;
        }
        Drawable raw = ContextCompat.getDrawable(requireContext(), R.drawable.ic_location);
        if (raw == null) {
            return null;
        }
        Drawable wrapped = DrawableCompat.wrap(raw.mutate());
        DrawableCompat.setTint(wrapped, color);
        return wrapped;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null && mapEnabled) {
            binding.viewerMap.onResume();
        }
    }

    @Override
    public void onPause() {
        if (binding != null && mapEnabled) {
            binding.viewerMap.onPause();
        }
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        disposables.clear();
        liveMarkers.clear();
        if (binding != null) {
            binding.viewerMap.onDetach();
        }
        binding = null;
        super.onDestroyView();
    }
}
