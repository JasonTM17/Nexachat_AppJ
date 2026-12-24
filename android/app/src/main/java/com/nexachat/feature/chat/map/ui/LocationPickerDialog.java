package com.nexachat.feature.chat.map.ui;


import com.nexachat.feature.chat.map.model.LocationPrivacyRules;
import com.nexachat.feature.chat.map.dto.MapPlaceDto;
import com.nexachat.feature.chat.map.model.MapTileConfiguration;
import com.nexachat.feature.chat.map.repository.MapsRepository;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.nexachat.R;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.databinding.DialogLocationPickerBinding;
import com.nexachat.databinding.ItemPlaceResultBinding;
import com.nexachat.feature.chat.model.CurrentLocationFetcher;
import com.nexachat.feature.chat.model.LocationPickerRules;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.ui.model.ImeInsets;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import java.util.List;
import java.util.Locale;
import javax.inject.Inject;
import org.osmdroid.api.IGeoPoint;
import org.osmdroid.events.MapListener;
import org.osmdroid.events.ScrollEvent;
import org.osmdroid.events.ZoomEvent;
import org.osmdroid.tileprovider.tilesource.TileSourceFactory;
import org.osmdroid.util.GeoPoint;

/**
 * Full map picker: the pin is a fixed screen cursor, so the spot being sent is
 * always the map center under it. Place search and reverse geocoding go through
 * our own proxy and are never offered in an end-to-end encrypted conversation,
 * because handing a live position to a third-party geocoder would leak exactly
 * what that chat is meant to protect.
 */
@AndroidEntryPoint
public final class LocationPickerDialog extends NexaBottomSheetFragment {

    public static final String TAG = "location_picker";

    private static final String ARG_E2EE = "e2ee";
    private static final String STATE_CHOSEN_PLACE = "picker.chosenPlace";
    private static final String STATE_RESOLVED_ADDRESS = "picker.resolvedAddress";
    private static final String STATE_ADDRESS_FALLBACK = "picker.addressFallback";
    private static final String STATE_GEOCODER_AVAILABLE = "picker.geocoderAvailable";
    private static final String STATE_CENTERED_ON_USER = "picker.centeredOnUser";
    private static final String STATE_HAS_MAP_CENTER = "picker.hasMapCenter";
    private static final String STATE_MAP_LAT = "picker.mapLat";
    private static final String STATE_MAP_LON = "picker.mapLon";
    private static final String STATE_MAP_ZOOM = "picker.mapZoom";
    private static final int WORLD_ZOOM = 3;
    private static final int STREET_ZOOM = 16;
    private static final int SEARCH_LIMIT = 5;

    /** Receives the chosen spot; the host confirms and sends it. */
    public interface Host {
        void onPlacePicked(double latitude, double longitude, @Nullable String label);
    }

    @Inject
    public MapsRepository mapsRepository;

    /** Latest search / reverse-geocode request only; a newer one cancels the stale reply. */
    private final SerialDisposable searchRequest = new SerialDisposable();
    private final SerialDisposable reverseRequest = new SerialDisposable();
    private final Handler handler = new Handler(Looper.getMainLooper());
    @Nullable private Runnable pendingAddress;
    @Nullable private String resolvedAddress;
    @Nullable private String chosenPlaceLabel;
    private boolean endToEndEncrypted;
    private boolean geocoderAvailable = true;
    private boolean centeredOnUser;
    private boolean restoringMapCenter;
    private DialogLocationPickerBinding binding;

    @NonNull
    public static LocationPickerDialog newInstance(boolean endToEndEncrypted) {
        Bundle args = new Bundle();
        args.putBoolean(ARG_E2EE, endToEndEncrypted);
        LocationPickerDialog dialog = new LocationPickerDialog();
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
        binding = DialogLocationPickerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = getArguments();
        endToEndEncrypted = args != null && args.getBoolean(ARG_E2EE, false);
        // SOFT_INPUT_ADJUST_RESIZE handles the search keyboard; ime() padding on top
        // would double-lift the map and push the share actions off-screen.
        ImeInsets.applySystemBarBottomPadding(view);
        boolean mapTilesAllowed = LocationPrivacyRules.shouldLoadNetworkTiles(endToEndEncrypted);
        if (mapTilesAllowed) {
            binding.pickerMap.setTileSource(TileSourceFactory.MAPNIK);
            MapViewUxHelper.configureInteractive(binding.pickerMap);
            binding.pickerMap.getController().setZoom((double) WORLD_ZOOM);
            binding.pickerZoomControls.setVisibility(View.VISIBLE);
            binding.pickerZoomIn.setOnClickListener(ignored -> {
                if (binding != null) {
                    binding.pickerMap.getController().zoomIn();
                    MapViewUxHelper.syncZoomButtons(
                            binding.pickerMap, binding.pickerZoomIn, binding.pickerZoomOut);
                }
            });
            binding.pickerZoomOut.setOnClickListener(ignored -> {
                if (binding != null) {
                    binding.pickerMap.getController().zoomOut();
                    MapViewUxHelper.syncZoomButtons(
                            binding.pickerMap, binding.pickerZoomIn, binding.pickerZoomOut);
                }
            });
            binding.pickerMap.setMapListener(new MapListener() {
                @Override
                public boolean onScroll(ScrollEvent event) {
                    onMapMoved();
                    return true;
                }

                @Override
                public boolean onZoom(ZoomEvent event) {
                    if (binding != null) {
                        MapViewUxHelper.syncZoomButtons(
                                binding.pickerMap, binding.pickerZoomIn, binding.pickerZoomOut);
                    }
                    onMapMoved();
                    return true;
                }
            });
            MapViewUxHelper.syncZoomButtons(
                    binding.pickerMap, binding.pickerZoomIn, binding.pickerZoomOut);
        } else {
            // Defense in depth: no OSM tile fetches even if an E2EE picker is opened.
            binding.pickerMap.setUseDataConnection(false);
            binding.pickerMap.setMultiTouchControls(false);
            binding.pickerMap.setClickable(false);
            binding.pickerZoomControls.setVisibility(View.GONE);
        }
        boolean restored = savedInstanceState != null;
        if (restored) {
            chosenPlaceLabel = savedInstanceState.getString(STATE_CHOSEN_PLACE);
            resolvedAddress = savedInstanceState.getString(STATE_RESOLVED_ADDRESS);
            geocoderAvailable = savedInstanceState.getBoolean(STATE_GEOCODER_AVAILABLE, true);
            centeredOnUser = savedInstanceState.getBoolean(STATE_CENTERED_ON_USER, false);
            if (savedInstanceState.getBoolean(STATE_HAS_MAP_CENTER, false)) {
                double lat = savedInstanceState.getDouble(STATE_MAP_LAT);
                double lon = savedInstanceState.getDouble(STATE_MAP_LON);
                double zoom = savedInstanceState.getDouble(STATE_MAP_ZOOM, WORLD_ZOOM);
                if (LocationPickerRules.isPlaceable(lat, lon)) {
                    restoringMapCenter = true;
                    binding.pickerMap.getController().setZoom(zoom);
                    binding.pickerMap.getController().setCenter(new GeoPoint(lat, lon));
                    // Replaying the saved center must not clear the chosen place or geocode again.
                    binding.pickerMap.post(() -> restoringMapCenter = false);
                }
            }
        }
        if (endToEndEncrypted) {
            // Never reveal that a position is being looked up in an encrypted chat.
            binding.pickerSearchLayout.setVisibility(View.GONE);
            binding.pickerSearchButton.setVisibility(View.GONE);
            binding.pickerCurrentButton.setVisibility(View.GONE);
            geocoderAvailable = false;
        } else if (restored && !geocoderAvailable) {
            // The proxy geocoder answered 404 before rotation; keep search hidden.
            binding.pickerSearchLayout.setVisibility(View.GONE);
            binding.pickerSearchButton.setVisibility(View.GONE);
        }
        binding.pickerSearchButton.setOnClickListener(ignored -> submitSearch());
        binding.pickerSearchInput.setOnEditorActionListener((field, actionId, keyEvent) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                submitSearch();
                return true;
            }
            return false;
        });
        binding.pickerSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (binding != null && (s == null || s.toString().trim().isEmpty())) {
                    binding.pickerResults.setVisibility(View.GONE);
                    binding.pickerResults.removeAllViews();
                }
            }
        });
        binding.pickerCurrentButton.setOnClickListener(ignored -> centerOnUser(true));
        binding.pickerCancel.setOnClickListener(ignored -> dismiss());
        binding.pickerShare.setOnClickListener(ignored -> sharePicked());
        if (restored) {
            renderRestoredAddress(savedInstanceState.getString(STATE_ADDRESS_FALLBACK));
        } else {
            binding.pickerAddress.setText(R.string.picker_center_hint);
        }
        if (LocationPrivacyRules.shouldAutoCenterOnOpen(endToEndEncrypted, restored)) {
            centerOnUser(false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_CHOSEN_PLACE, chosenPlaceLabel);
        outState.putString(STATE_RESOLVED_ADDRESS, resolvedAddress);
        outState.putBoolean(STATE_GEOCODER_AVAILABLE, geocoderAvailable);
        outState.putBoolean(STATE_CENTERED_ON_USER, centeredOnUser);
        if (binding == null) {
            return;
        }
        CharSequence displayed = binding.pickerAddress.getText();
        String addressText = displayed == null ? null : displayed.toString();
        if (addressText != null && addressText.equals(
                binding.getRoot().getContext().getString(R.string.picker_address_resolving))) {
            // A lookup in flight cannot resume after recreation; fall back to the hint.
            addressText = null;
        }
        outState.putString(STATE_ADDRESS_FALLBACK, addressText);
        IGeoPoint center = binding.pickerMap.getMapCenter();
        if (center != null && LocationPickerRules.isPlaceable(
                center.getLatitude(), center.getLongitude())) {
            outState.putBoolean(STATE_HAS_MAP_CENTER, true);
            outState.putDouble(STATE_MAP_LAT, center.getLatitude());
            outState.putDouble(STATE_MAP_LON, center.getLongitude());
            outState.putDouble(STATE_MAP_ZOOM, binding.pickerMap.getZoomLevelDouble());
        }
    }

    private void renderRestoredAddress(@Nullable String fallbackText) {
        if (binding == null) {
            return;
        }
        if (resolvedAddress != null && !resolvedAddress.isBlank()) {
            binding.pickerAddress.setText(resolvedAddress);
        } else if (chosenPlaceLabel != null && !chosenPlaceLabel.isBlank()) {
            binding.pickerAddress.setText(chosenPlaceLabel);
        } else if (fallbackText != null) {
            binding.pickerAddress.setText(fallbackText);
        } else {
            binding.pickerAddress.setText(R.string.picker_center_hint);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null) {
            binding.pickerMap.onResume();
        }
    }

    @Override
    public void onPause() {
        if (binding != null) {
            binding.pickerMap.onPause();
        }
        handler.removeCallbacksAndMessages(null);
        pendingAddress = null;
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        // Cancel in-flight geocoder replies without permanently disposing the holders,
        // so a recreated view can reuse them.
        searchRequest.set(null);
        reverseRequest.set(null);
        if (binding != null) {
            binding.pickerMap.onDetach();
        }
        binding = null;
        super.onDestroyView();
    }

    private void onMapMoved() {
        if (restoringMapCenter) {
            return;
        }
        // A hand-moved map is no longer the place that was searched or resolved.
        // Drop any reply still in flight for the previous position.
        reverseRequest.set(null);
        chosenPlaceLabel = null;
        resolvedAddress = null;
        if (binding == null) {
            return;
        }
        binding.pickerAddress.setText(R.string.picker_center_hint);
        queueAddress();
    }

    private void queueAddress() {
        if (pendingAddress != null) {
            handler.removeCallbacks(pendingAddress);
        }
        if (!LocationPickerRules.shouldOfferReverseAddress(endToEndEncrypted, geocoderAvailable)) {
            return;
        }
        pendingAddress = this::loadAddress;
        handler.postDelayed(pendingAddress, LocationPickerRules.SEARCH_DEBOUNCE_MS);
    }

    private void loadAddress() {
        IGeoPoint center = centerPoint();
        if (center == null || binding == null) {
            return;
        }
        double latitude = LocationPickerRules.roundCoordinate(center.getLatitude());
        double longitude = LocationPickerRules.roundCoordinate(center.getLongitude());
        binding.pickerAddress.setText(R.string.picker_address_resolving);
        reverseRequest.set(mapsRepository.reverse(latitude, longitude)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> onAddressResult(result, latitude, longitude),
                        ignored -> showCoordinate(latitude, longitude)));
    }

    private void onAddressResult(ApiResult<String> result, double latitude, double longitude) {
        if (binding == null) {
            return;
        }
        if (result instanceof ApiResult.Success<String> success) {
            String address = success.getBody() == null ? "" : success.getBody().trim();
            if (address.isEmpty()) {
                binding.pickerAddress.setText(R.string.picker_address_unavailable);
                showCoordinate(latitude, longitude);
                return;
            }
            resolvedAddress = address;
            binding.pickerAddress.setText(address);
            return;
        }
        if (result instanceof ApiResult.HttpError<?> http && http.getStatus() == 404) {
            // The server has the geocoder switched off: stop asking, keep the map.
            geocoderAvailable = false;
            binding.pickerSearchLayout.setVisibility(View.GONE);
            binding.pickerSearchButton.setVisibility(View.GONE);
        }
        showCoordinate(latitude, longitude);
    }

    private void showCoordinate(double latitude, double longitude) {
        if (binding == null) {
            return;
        }
        binding.pickerAddress.setText(getString(R.string.shared_coordinate_label,
                getString(R.string.shared_location_title),
                getString(R.string.shared_coordinate_pair, SharedContent.formatCoordinate(latitude),
                        SharedContent.formatCoordinate(longitude))));
    }

    private void submitSearch() {
        if (binding == null) {
            return;
        }
        CharSequence typed = binding.pickerSearchInput.getText();
        String query = typed == null ? "" : typed.toString();
        if (!LocationPickerRules.shouldSearch(query)) {
            return;
        }
        binding.pickerResults.removeAllViews();
        binding.pickerResults.setVisibility(View.VISIBLE);
        // A newer search supersedes any slower reply still in flight.
        searchRequest.set(mapsRepository.search(query.trim(), SEARCH_LIMIT)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::renderSearchResult, ignored -> renderSearchFailure()));
    }

    private void renderSearchResult(ApiResult<List<MapPlaceDto>> result) {
        if (binding == null) {
            return;
        }
        if (result instanceof ApiResult.Success<List<MapPlaceDto>> success) {
            renderResults(success.getBody());
            return;
        }
        if (result instanceof ApiResult.HttpError<?> http && http.getStatus() == 404) {
            geocoderAvailable = false;
            binding.pickerSearchLayout.setVisibility(View.GONE);
            binding.pickerSearchButton.setVisibility(View.GONE);
        }
        // An offline or failed search is not the same as a query with no matches.
        renderSearchFailure();
    }

    private void renderResults(List<MapPlaceDto> places) {
        if (binding == null) {
            return;
        }
        binding.pickerResults.removeAllViews();
        if (places == null || places.isEmpty()) {
            renderNoResults();
            return;
        }
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (MapPlaceDto place : places) {
            ItemPlaceResultBinding row = ItemPlaceResultBinding.inflate(
                    inflater, binding.pickerResults, false);
            String label = LocationPickerRules.labelForPlace(place.getName(), place.getDisplayName());
            row.placeName.setText(label);
            String address = place.getAddress() == null ? "" : place.getAddress();
            if (address.isEmpty()) {
                row.placeAddress.setVisibility(View.GONE);
            } else {
                row.placeAddress.setText(address);
            }
            row.getRoot().setOnClickListener(ignored -> choosePlace(place, label));
            binding.pickerResults.addView(row.getRoot());
        }
        binding.pickerResults.setVisibility(View.VISIBLE);
    }

    private void renderNoResults() {
        renderSearchMessage(R.string.picker_search_empty);
    }

    private void renderSearchFailure() {
        renderSearchMessage(R.string.picker_search_failed);
    }

    /** Non-interactive row that reports an empty, failed, or unavailable search. */
    private void renderSearchMessage(@StringRes int messageRes) {
        if (binding == null) {
            return;
        }
        binding.pickerResults.removeAllViews();
        ItemPlaceResultBinding row = ItemPlaceResultBinding.inflate(
                LayoutInflater.from(requireContext()), binding.pickerResults, false);
        row.placeName.setText(messageRes);
        row.placeAddress.setVisibility(View.GONE);
        row.getRoot().setClickable(false);
        row.getRoot().setFocusable(false);
        binding.pickerResults.addView(row.getRoot());
        binding.pickerResults.setVisibility(View.VISIBLE);
    }

    private void choosePlace(MapPlaceDto place, @Nullable String label) {
        if (binding == null || place.getLat() == null || place.getLon() == null) {
            return;
        }
        binding.pickerResults.setVisibility(View.GONE);
        searchRequest.set(null);
        chosenPlaceLabel = label;
        resolvedAddress = place.getAddress() == null || place.getAddress().isBlank()
                ? label : place.getAddress();
        binding.pickerAddress.setText(resolvedAddress);
        // The searched place already carries its own name and address; keep them while
        // the map recenters instead of clearing them and reverse-geocoding the same spot.
        centerOn(place.getLat(), place.getLon(), STREET_ZOOM, true);
    }

    /** Centers the map and keeps the pin cursor over the same spot. */
    private void centerOn(double latitude, double longitude, int zoom) {
        centerOn(latitude, longitude, zoom, false);
    }

    /**
     * Programmatic camera moves fire the map listeners like hand gestures. A recenter
     * onto a picked search result must not be mistaken for a hand pan that discards the
     * chosen place and asks the geocoder again.
     */
    private void centerOn(double latitude, double longitude, int zoom, boolean keepChosenPlace) {
        if (binding == null) {
            return;
        }
        if (keepChosenPlace) {
            restoringMapCenter = true;
        }
        binding.pickerMap.getController().setZoom((double) zoom);
        binding.pickerMap.getController().setCenter(new GeoPoint(latitude, longitude));
        if (keepChosenPlace) {
            binding.pickerMap.post(() -> restoringMapCenter = false);
        }
        MapViewUxHelper.syncZoomButtons(
                binding.pickerMap, binding.pickerZoomIn, binding.pickerZoomOut);
        centeredOnUser = true;
        if (!keepChosenPlace) {
            queueAddress();
        }
    }

    private void centerOnUser(boolean announceFailure) {
        if (!isAdded()) {
            return;
        }
        CurrentLocationFetcher.fetch(requireContext(), (location, status) -> {
            if (binding == null || !isAdded()) {
                return;
            }
            if (status == CurrentLocationFetcher.Status.OK && location != null) {
                centerOn(location.getLatitude(), location.getLongitude(), STREET_ZOOM);
                return;
            }
            if (status == CurrentLocationFetcher.Status.DISABLED && !centeredOnUser) {
                binding.pickerAddress.setText(R.string.location_disabled);
                return;
            }
            if (announceFailure) {
                binding.pickerAddress.setText(R.string.picker_location_unavailable);
            }
        });
    }

    @Nullable
    private IGeoPoint centerPoint() {
        if (binding == null
                || binding.pickerMap.getWidth() == 0
                || binding.pickerMap.getHeight() == 0) {
            return null;
        }
        try {
            return binding.pickerMap.getProjection().fromPixels(
                    binding.pickerMap.getWidth() / 2, binding.pickerMap.getHeight() / 2);
        } catch (RuntimeException notMeasured) {
            return null;
        }
    }

    private void sharePicked() {
        if (binding == null) {
            return;
        }
        IGeoPoint center = centerPoint();
        if (center == null) {
            binding.pickerAddress.setText(R.string.picker_center_hint);
            return;
        }
        double latitude = LocationPickerRules.roundCoordinate(center.getLatitude());
        double longitude = LocationPickerRules.roundCoordinate(center.getLongitude());
        String label = chosenPlaceLabel != null ? chosenPlaceLabel : resolvedAddress;
        dismiss();
        Host host = host();
        if (host != null) {
            host.onPlacePicked(latitude, longitude, label);
        }
    }

    @Nullable
    private Host host() {
        Fragment parent = getParentFragment();
        if (parent instanceof Host) {
            return (Host) parent;
        }
        return getActivity() instanceof Host ? (Host) getActivity() : null;
    }
}
