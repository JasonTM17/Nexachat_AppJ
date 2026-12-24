package com.nexachat.feature.chat.map.ui;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.osmdroid.views.CustomZoomButtonsController;
import org.osmdroid.views.MapView;

/**
 * Shared osmdroid UX tuning for in-app map sheets: hides osmdroid's oversized
 * bottom-center zoom squares, scales tiles for high-DPI displays, prevents
 * scrolling past map poles, and stops parent BottomSheetDialog containers from
 * stealing vertical pans or pinch-to-zoom gestures.
 */
final class MapViewUxHelper {

    static final double MIN_ZOOM = 3.0;
    static final double MAX_ZOOM = 20.0;
    private static final double ZOOM_EPSILON = 0.05;
    private static final float DISABLED_ALPHA = 0.38f;

    private MapViewUxHelper() { }

    @SuppressLint("ClickableViewAccessibility")
    static void configureInteractive(@NonNull MapView map) {
        map.getZoomController().setVisibility(CustomZoomButtonsController.Visibility.NEVER);
        map.setMultiTouchControls(true);
        map.setClickable(true);
        map.setMinZoomLevel(MIN_ZOOM);
        map.setMaxZoomLevel(MAX_ZOOM);
        map.setTilesScaledToDpi(true);
        map.setHorizontalMapRepetitionEnabled(true);
        map.setVerticalMapRepetitionEnabled(false);
        map.setScrollableAreaLimitLatitude(
                MapView.getTileSystem().getMaxLatitude(),
                MapView.getTileSystem().getMinLatitude(),
                0);
        map.setOnTouchListener((view, event) -> {
            ViewParent parent = view.getParent();
            if (parent != null) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN
                        || action == MotionEvent.ACTION_POINTER_DOWN
                        || action == MotionEvent.ACTION_MOVE) {
                    parent.requestDisallowInterceptTouchEvent(true);
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    parent.requestDisallowInterceptTouchEvent(false);
                }
            }
            return false;
        });
    }

    static void syncZoomButtons(
            @NonNull MapView map,
            @Nullable View zoomInButton,
            @Nullable View zoomOutButton) {
        double zoom = map.getZoomLevelDouble();
        double max = map.getMaxZoomLevel();
        double min = map.getMinZoomLevel();
        boolean canZoomIn = zoom < max - ZOOM_EPSILON;
        boolean canZoomOut = zoom > min + ZOOM_EPSILON;
        applyEnabled(zoomInButton, canZoomIn);
        applyEnabled(zoomOutButton, canZoomOut);
    }

    private static void applyEnabled(@Nullable View button, boolean enabled) {
        if (button == null) {
            return;
        }
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1.0f : DISABLED_ALPHA);
    }
}
