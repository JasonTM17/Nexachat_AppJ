package com.nexachat.feature.chat.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import com.bumptech.glide.Glide;
import com.bumptech.glide.signature.ObjectKey;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.slider.Slider;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.chat.adapter.MessageListAdapter;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import com.nexachat.feature.chat.model.WallpaperCatalog;
import com.nexachat.feature.chat.model.WallpaperDimSaveGate;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/**
 * Coordinates chat wallpaper backdrop rendering and wallpaper picker dialog
 * binding, extracted from {@link ChatFragment} to keep UI rendering modular.
 */
public final class ChatWallpaperBinder {

    @FunctionalInterface
    public interface ColorResolver {
        int resolveColor(int attrRes);
    }

    private ChatWallpaperBinder() { }

    public static boolean isWallpaperRendered(@Nullable ChatViewModel.WallpaperState wp) {
        if (wp == null || wp.isDefault()) {
            return false;
        }
        if (wp.hasLocalPhoto() && wp.getLocalPhotoPath() != null) {
            return true;
        }
        if (WallpaperCatalog.isPhotoKey(wp.getPresetKey())) {
            return true;
        }
        return WallpaperCatalog.byKey(wp.getPresetKey()) != null;
    }

    public static void render(
            @NonNull Fragment fragment,
            @NonNull FragmentChatBinding binding,
            @Nullable MessageListAdapter adapter,
            @NonNull String conversationId,
            @Nullable ChatViewModel.WallpaperState wp) {
        if (adapter != null) {
            adapter.setWallpaperActive(isWallpaperRendered(wp));
        }
        if (wp == null || wp.isDefault()) {
            clearWallpaperViews(fragment, binding);
            return;
        }
        if (wp.hasLocalPhoto() && wp.getLocalPhotoPath() != null) {
            binding.chatWallpaperImage.setVisibility(View.VISIBLE);
            Glide.with(fragment)
                    .load(new File(wp.getLocalPhotoPath()))
                    .signature(new ObjectKey(wp.getLocalPhotoModifiedMs()))
                    .centerCrop()
                    .into(binding.chatWallpaperImage);
            applyScrim(binding, wp.getDim(), 0.15f);
            return;
        }
        if (WallpaperCatalog.isPhotoKey(wp.getPresetKey())) {
            String photoUrl = AppConfig.absoluteMediaUrl(
                    WallpaperCatalog.photoUrl(conversationId, wp.getPresetKey()));
            if (photoUrl == null) {
                clearWallpaperViews(fragment, binding);
                return;
            }
            binding.chatWallpaperImage.setVisibility(View.VISIBLE);
            Glide.with(fragment)
                    .load(photoUrl)
                    .centerCrop()
                    .into(binding.chatWallpaperImage);
            applyScrim(binding, wp.getDim(), 0.15f);
            return;
        }
        WallpaperCatalog.Preset preset = WallpaperCatalog.byKey(wp.getPresetKey());
        if (preset == null) {
            clearWallpaperViews(fragment, binding);
            return;
        }
        Glide.with(fragment).clear(binding.chatWallpaperImage);
        binding.chatWallpaperImage.setImageDrawable(createWallpaperDrawable(preset, 0f));
        binding.chatWallpaperImage.setVisibility(View.VISIBLE);
        applyScrim(binding, wp.getDim(), 0.08f);
    }

    // Slider owns its drag, click and accessibility handling; this listener only observes
    // the raw touch stream to arm the save gate before the DOWN snap, then returns false.
    @SuppressLint("ClickableViewAccessibility")
    @NonNull
    public static Observer<ChatViewModel.WallpaperState> bindSettings(
            @NonNull Fragment fragment,
            @NonNull View content,
            @NonNull ChatViewModel viewModel,
            @NonNull ColorResolver colorResolver,
            @NonNull Runnable launchPhotoPicker) {
        Context context = fragment.requireContext();
        HorizontalScrollView scroll = content.findViewById(R.id.wallpaperPresetScroll);
        A11yContainerRules.suppressFocusTarget(scroll);
        LinearLayout container = content.findViewById(R.id.wallpaperPresetContainer);
        Slider dimSlider = content.findViewById(R.id.wallpaperDimSlider);
        MaterialButton photoButton = content.findViewById(R.id.wallpaperCustomPhotoButton);
        MaterialButton resetButton = content.findViewById(R.id.wallpaperResetButton);
        TextView wallpaperStatus = content.findViewById(R.id.wallpaperStatus);

        float density = context.getResources().getDisplayMetrics().density;
        int swatchSize = Math.round(48f * density);
        int swatchMargin = Math.round(8f * density);
        float radius = 12f * density;
        int strokeSelected = colorResolver.resolveColor(
                androidx.appcompat.R.attr.colorPrimary);
        int strokeNormal = colorResolver.resolveColor(
                com.google.android.material.R.attr.colorOutline);
        int surfaceColor = colorResolver.resolveColor(
                com.google.android.material.R.attr.colorSurfaceVariant);

        List<FrameLayout> swatches = new ArrayList<>();
        List<String> swatchKeys = new ArrayList<>();
        List<WallpaperCatalog.Preset> choices = new ArrayList<>();
        choices.add(null);
        choices.addAll(WallpaperCatalog.PRESETS);

        for (WallpaperCatalog.Preset preset : choices) {
            FrameLayout tile = new FrameLayout(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(swatchSize, swatchSize);
            lp.setMarginEnd(swatchMargin);
            tile.setLayoutParams(lp);
            tile.setClickable(true);
            tile.setFocusable(true);
            tile.setContentDescription(preset == null
                    ? context.getString(R.string.wallpaper_default)
                    : context.getString(preset.nameRes));

            View fill = new View(context);
            fill.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            if (preset == null) {
                GradientDrawable def = new GradientDrawable();
                def.setColor(surfaceColor);
                def.setCornerRadius(radius);
                fill.setBackground(def);
            } else {
                fill.setBackground(createWallpaperDrawable(preset, radius));
            }
            tile.addView(fill);

            ImageView check = new ImageView(context);
            int checkSize = Math.round(20f * density);
            FrameLayout.LayoutParams checkLp = new FrameLayout.LayoutParams(checkSize, checkSize);
            checkLp.gravity = Gravity.CENTER;
            check.setLayoutParams(checkLp);
            check.setImageResource(R.drawable.ic_check_circle);
            check.setColorFilter(preset == null ? strokeSelected : Color.WHITE);
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            check.setVisibility(View.GONE);
            tile.addView(check);

            tile.setOnClickListener(v -> {
                if (preset == null) {
                    viewModel.resetWallpaper();
                } else {
                    viewModel.setWallpaperPreset(preset.key, Math.round(dimSlider.getValue()));
                }
            });
            swatches.add(tile);
            swatchKeys.add(preset == null ? null : preset.key);
            container.addView(tile);
        }

        WallpaperDimSaveGate dimSaves = new WallpaperDimSaveGate();
        // Outside a vertical scroller BaseSlider snaps on ACTION_DOWN and sends a fromUser
        // change before onStartTrackingTouch. Arm the gate first (this listener returns
        // false, so Slider.onTouchEvent still handles the gesture).
        dimSlider.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dimSaves.beginTouch();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    // A normal stop already released the gate in the same event. If the
                    // slider skipped onStopTrackingTouch (for example it became disabled
                    // mid-gesture), clear the armed state on the next loop.
                    view.post(() -> dimSaves.endTouch());
                    break;
                default:
                    break;
            }
            return false;
        });
        dimSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (dimSaves.changeFromUser(fromUser)) {
                viewModel.setWallpaperDim(Math.round(value));
            }
        });
        dimSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull Slider slider) {
                dimSaves.beginTouch();
            }

            @Override
            public void onStopTrackingTouch(@NonNull Slider slider) {
                if (dimSaves.endTouch()) {
                    viewModel.setWallpaperDim(Math.round(slider.getValue()));
                }
            }
        });
        photoButton.setOnClickListener(v -> launchPhotoPicker.run());
        resetButton.setOnClickListener(v -> viewModel.resetWallpaper());

        Observer<ChatViewModel.WallpaperState> observer = wp -> {
            if (wp == null) {
                return;
            }
            boolean enabled = !wp.isBusy();
            photoButton.setEnabled(enabled);
            resetButton.setEnabled(enabled && !wp.isDefault());
            dimSlider.setEnabled(enabled && !wp.isDefault());

            float targetDim = (wp.getDim() / 10) * 10f;
            float clampedDim = Math.max(0f, Math.min(80f, targetDim));
            dimSaves.beginSync();
            try {
                if (Math.abs(dimSlider.getValue() - clampedDim) >= 1f) {
                    dimSlider.setValue(clampedDim);
                }
            } finally {
                dimSaves.endSync();
            }

            boolean isPhoto = wp.hasLocalPhoto() || WallpaperCatalog.isPhotoKey(wp.getPresetKey());
            photoButton.setSelected(isPhoto);
            androidx.core.view.ViewCompat.setStateDescription(photoButton, isPhoto
                    ? photoButton.getContext().getString(R.string.forward_selected) : null);
            for (int i = 0; i < swatches.size(); i++) {
                FrameLayout tile = swatches.get(i);
                String key = swatchKeys.get(i);
                boolean selected = !isPhoto && Objects.equals(key, wp.getPresetKey());
                tile.setEnabled(enabled);
                tile.setSelected(selected);
                androidx.core.view.ViewCompat.setStateDescription(tile, selected
                        ? tile.getContext().getString(R.string.forward_selected) : null);
                if (tile.getChildCount() > 1) {
                    tile.getChildAt(1).setVisibility(selected ? View.VISIBLE : View.GONE);
                }
                GradientDrawable border = new GradientDrawable();
                border.setColor(Color.TRANSPARENT);
                border.setCornerRadius(radius);
                border.setStroke(
                        selected ? Math.round(3f * density) : Math.round(1f * density),
                        selected ? strokeSelected : strokeNormal);
                tile.setForeground(border);
            }

            if (wp.getError() != null) {
                wallpaperStatus.setText(R.string.wallpaper_save_failed);
                wallpaperStatus.setVisibility(View.VISIBLE);
            } else {
                wallpaperStatus.setVisibility(View.GONE);
            }
        };
        viewModel.getWallpaperState().observe(fragment.getViewLifecycleOwner(), observer);
        return observer;
    }

    private static void clearWallpaperViews(
            @NonNull Fragment fragment, @NonNull FragmentChatBinding binding) {
        Glide.with(fragment).clear(binding.chatWallpaperImage);
        binding.chatWallpaperImage.setImageDrawable(null);
        binding.chatWallpaperImage.setVisibility(View.GONE);
        binding.chatWallpaperScrim.setVisibility(View.GONE);
    }

    private static void applyScrim(
            @NonNull FragmentChatBinding binding, int dimPercent, float minFraction) {
        int alpha = Math.round(255f * Math.max(minFraction, Math.min(0.80f, dimPercent / 100f)));
        binding.chatWallpaperScrim.setBackgroundColor(Color.argb(alpha, 0, 0, 0));
        binding.chatWallpaperScrim.setVisibility(View.VISIBLE);
    }

    @NonNull
    private static GradientDrawable createWallpaperDrawable(
            @NonNull WallpaperCatalog.Preset preset, float cornerRadiusPx) {
        int a = Math.round(preset.angle) % 360;
        if (a < 0) a += 360;
        GradientDrawable.Orientation orientation = switch (a) {
            case 45 -> GradientDrawable.Orientation.BL_TR;
            case 90 -> GradientDrawable.Orientation.BOTTOM_TOP;
            case 135 -> GradientDrawable.Orientation.BR_TL;
            case 180 -> GradientDrawable.Orientation.RIGHT_LEFT;
            case 225 -> GradientDrawable.Orientation.TR_BL;
            case 270 -> GradientDrawable.Orientation.TOP_BOTTOM;
            case 315 -> GradientDrawable.Orientation.TL_BR;
            default -> GradientDrawable.Orientation.BL_TR;
        };
        GradientDrawable drawable = new GradientDrawable(orientation, preset.colors);
        if (cornerRadiusPx > 0f) {
            drawable.setCornerRadius(cornerRadiusPx);
        }
        return drawable;
    }
}
