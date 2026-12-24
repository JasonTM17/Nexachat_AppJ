package com.nexachat.feature.feed.ui;

import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.nexachat.R;
import com.nexachat.databinding.DialogProfilePhotoViewerBinding;
import com.nexachat.databinding.ItemProfilePhotoPageBinding;
import com.nexachat.feature.media.ui.ZoomableMediaImageView;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.feed.model.ProfilePhotoViewerInsetsPolicy;
import com.nexachat.feature.feed.model.ProfilePhotoViewerRules;
/**
 * Facebook-style fullscreen viewer for the cover and avatar shown on an
 * author profile sheet. Dark backdrop, X and Back/swipe-down to dismiss,
 * pinch/double-tap zoom via {@link ZoomableMediaImageView}, a caption naming
 * the person and photo kind, and per-page loading/error/retry states. When
 * both photos exist the pager opens on the tapped one and swipes between
 * them.
 */
public final class ProfilePhotoViewerDialogFragment extends DialogFragment {

    public static final String TAG = "profile_photo_viewer";

    private static final String ARG_NAME = "name";
    private static final String ARG_URLS = "urls";
    private static final String ARG_KINDS = "kinds";
    private static final String ARG_START = "startIndex";

    private final ViewPager2.OnPageChangeCallback pageChangeCallback =
            new ViewPager2.OnPageChangeCallback() {
                @Override
                public void onPageSelected(int position) {
                    updateChrome(position);
                }
            };

    @Nullable private DialogProfilePhotoViewerBinding binding;
    @Nullable private PhotoPagerAdapter adapter;
    @Nullable private String pageName;
    private List<ProfilePhotoViewerRules.GalleryPhoto> pages = List.of();

    @NonNull
    public static ProfilePhotoViewerDialogFragment newInstance(
            @Nullable String displayName,
            @NonNull List<ProfilePhotoViewerRules.GalleryPhoto> gallery,
            int startIndex) {
        Bundle args = new Bundle();
        args.putString(ARG_NAME, displayName);
        ArrayList<String> urls = new ArrayList<>(gallery.size());
        ArrayList<Integer> kinds = new ArrayList<>(gallery.size());
        for (ProfilePhotoViewerRules.GalleryPhoto photo : gallery) {
            urls.add(photo.getUrl());
            kinds.add(photo.getKind().ordinal());
        }
        args.putStringArrayList(ARG_URLS, urls);
        args.putIntegerArrayList(ARG_KINDS, kinds);
        args.putInt(ARG_START, ProfilePhotoViewerRules.clampPage(startIndex, gallery.size()));
        ProfilePhotoViewerDialogFragment fragment = new ProfilePhotoViewerDialogFragment();
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, R.style.Theme_NexaChat_ProfilePhotoViewer);
    }

    @SuppressWarnings("deprecation") // Android 14 and earlier use explicit bar colors.
    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Dialog dialog = new Dialog(requireContext(), R.style.Theme_NexaChat_ProfilePhotoViewer);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
        Window window = dialog.getWindow();
        if (window != null) {
            int backdrop = ContextCompat.getColor(requireContext(), R.color.nexa_media_meta_surface);
            window.setBackgroundDrawable(new ColorDrawable(backdrop));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            // Draw edge-to-edge on every API level so the inset listener below is
            // the single place that keeps the chrome clear of bars and cutouts.
            WindowCompat.setDecorFitsSystemWindows(window, false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams attrs = window.getAttributes();
                attrs.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(attrs);
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                window.setStatusBarColor(backdrop);
                window.setNavigationBarColor(backdrop);
            }
        }
        return dialog;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = DialogProfilePhotoViewerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        DialogProfilePhotoViewerBinding ui = binding;
        if (ui == null) {
            return;
        }
        Bundle args = getArguments();
        pageName = args == null ? null : args.getString(ARG_NAME);
        pages = readPages(args);
        if (pages.isEmpty()) {
            dismissAllowingStateLoss();
            return;
        }
        int startIndex = ProfilePhotoViewerRules.clampPage(
                args == null ? 0 : args.getInt(ARG_START, 0), pages.size());

        ui.profilePhotoClose.setOnClickListener(v -> dismissAllowingStateLoss());
        adapter = new PhotoPagerAdapter(pages);
        ui.profilePhotoPager.setAdapter(adapter);
        ui.profilePhotoPager.setOffscreenPageLimit(1);
        ui.profilePhotoPager.setCurrentItem(startIndex, false);
        if (pages.size() < 2) {
            ui.profilePhotoPager.setUserInputEnabled(false);
        }
        ui.profilePhotoPager.registerOnPageChangeCallback(pageChangeCallback);
        applySystemBarInsets(ui);
        updateChrome(startIndex);
    }

    /**
     * Keeps the X close button below the status bar/cutout and the caption bar
     * above gesture/3-button navigation while the pager stays full-bleed behind
     * the system bars.
     */
    private void applySystemBarInsets(@NonNull DialogProfilePhotoViewerBinding ui) {
        View root = ui.getRoot();
        ViewGroup.MarginLayoutParams closeParams =
                (ViewGroup.MarginLayoutParams) ui.profilePhotoClose.getLayoutParams();
        final int baseCloseTop = closeParams.topMargin;
        final int baseCloseEnd = closeParams.getMarginEnd();
        final int baseBarStart = ui.profilePhotoBottomBar.getPaddingLeft();
        final int baseBarTop = ui.profilePhotoBottomBar.getPaddingTop();
        final int baseBarEnd = ui.profilePhotoBottomBar.getPaddingRight();
        final int baseBarBottom = ui.profilePhotoBottomBar.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            boolean rtl = ViewCompat.getLayoutDirection(view)
                    == ViewCompat.LAYOUT_DIRECTION_RTL;
            ViewGroup.MarginLayoutParams params =
                    (ViewGroup.MarginLayoutParams) ui.profilePhotoClose.getLayoutParams();
            params.topMargin = ProfilePhotoViewerInsetsPolicy.offset(baseCloseTop, bars.top);
            params.setMarginEnd(ProfilePhotoViewerInsetsPolicy.offset(
                    baseCloseEnd, rtl ? bars.left : bars.right));
            ui.profilePhotoClose.setLayoutParams(params);
            ui.profilePhotoBottomBar.setPadding(
                    ProfilePhotoViewerInsetsPolicy.offset(baseBarStart, bars.left),
                    baseBarTop,
                    ProfilePhotoViewerInsetsPolicy.offset(baseBarEnd, bars.right),
                    ProfilePhotoViewerInsetsPolicy.offset(baseBarBottom, bars.bottom));
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog != null && dialog.getWindow() != null) {
            dialog.getWindow().setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    @Override
    public void onDestroyView() {
        if (binding != null) {
            binding.profilePhotoPager.unregisterOnPageChangeCallback(pageChangeCallback);
            binding.profilePhotoPager.setAdapter(null);
        }
        adapter = null;
        pages = List.of();
        binding = null;
        super.onDestroyView();
    }

    @NonNull
    private static List<ProfilePhotoViewerRules.GalleryPhoto> readPages(@Nullable Bundle args) {
        if (args == null) {
            return List.of();
        }
        ArrayList<String> urls = args.getStringArrayList(ARG_URLS);
        ArrayList<Integer> kinds = args.getIntegerArrayList(ARG_KINDS);
        if (urls == null || kinds == null || urls.size() != kinds.size()) {
            return List.of();
        }
        ProfilePhotoViewerRules.PhotoKind[] values = ProfilePhotoViewerRules.PhotoKind.values();
        List<ProfilePhotoViewerRules.GalleryPhoto> result = new ArrayList<>(urls.size());
        for (int index = 0; index < urls.size(); index++) {
            String url = urls.get(index);
            Integer ordinal = kinds.get(index);
            if (url == null || url.isBlank() || ordinal == null
                    || ordinal < 0 || ordinal >= values.length) {
                continue;
            }
            result.add(new ProfilePhotoViewerRules.GalleryPhoto(values[ordinal], url));
        }
        return result;
    }

    private void updateChrome(int position) {
        DialogProfilePhotoViewerBinding ui = binding;
        if (ui == null || pages.isEmpty()) {
            return;
        }
        int index = ProfilePhotoViewerRules.clampPage(position, pages.size());
        ProfilePhotoViewerRules.PhotoKind kind = pages.get(index).getKind();
        String title = ProfilePhotoViewerRules.captionTitle(pageName);
        ui.profilePhotoCaption.setText(title);
        ui.profilePhotoCaption.setVisibility(title.isEmpty() ? View.GONE : View.VISIBLE);
        ui.profilePhotoKind.setText(kind == ProfilePhotoViewerRules.PhotoKind.COVER
                ? R.string.profile_photo_kind_cover : R.string.profile_photo_kind_avatar);
        String counter = ProfilePhotoViewerRules.counterLabel(index, pages.size());
        ui.profilePhotoCounter.setText(counter);
        ui.profilePhotoCounter.setVisibility(counter.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @NonNull
    private String photoImageDescription(@NonNull ProfilePhotoViewerRules.GalleryPhoto photo) {
        String kindLabel = getString(photo.getKind() == ProfilePhotoViewerRules.PhotoKind.COVER
                ? R.string.profile_photo_kind_cover : R.string.profile_photo_kind_avatar);
        String name = ProfilePhotoViewerRules.captionTitle(pageName);
        if (name.isEmpty()) {
            return kindLabel;
        }
        return getString(R.string.profile_photo_image_cd, name, kindLabel);
    }

    private final class PhotoPagerAdapter extends RecyclerView.Adapter<PhotoPageHolder> {
        private final List<ProfilePhotoViewerRules.GalleryPhoto> photos;

        public PhotoPagerAdapter(@NonNull List<ProfilePhotoViewerRules.GalleryPhoto> photos) {
            this.photos = List.copyOf(photos);
        }

        @NonNull
        @Override
        public PhotoPageHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemProfilePhotoPageBinding page = ItemProfilePhotoPageBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            ZoomableMediaImageView image = page.profilePhotoImage;
            image.setOnDismiss(() -> {
                if (isAdded()) {
                    dismissAllowingStateLoss();
                }
            });
            return new PhotoPageHolder(page);
        }

        @Override
        public void onBindViewHolder(@NonNull PhotoPageHolder holder, int position) {
            holder.bind(photos.get(position));
        }

        @Override
        public void onViewRecycled(@NonNull PhotoPageHolder holder) {
            holder.recycle();
            super.onViewRecycled(holder);
        }

        @Override
        public int getItemCount() {
            return photos.size();
        }
    }

    private final class PhotoPageHolder extends RecyclerView.ViewHolder {
        private final ItemProfilePhotoPageBinding page;
        private final ProfilePhotoViewerRules.LoadState loadState =
                new ProfilePhotoViewerRules.LoadState();
        @Nullable private ProfilePhotoViewerRules.GalleryPhoto boundPhoto;

        public PhotoPageHolder(@NonNull ItemProfilePhotoPageBinding page) {
            super(page.getRoot());
            this.page = page;
            page.profilePhotoRetry.setOnClickListener(v -> retryLoad());
        }

        public void bind(@NonNull ProfilePhotoViewerRules.GalleryPhoto photo) {
            boundPhoto = photo;
            loadState.reset();
            load(photo);
        }

        public void retryLoad() {
            ProfilePhotoViewerRules.GalleryPhoto photo = boundPhoto;
            if (photo == null || !loadState.canRetry()) {
                return;
            }
            load(photo);
        }

        public void load(@NonNull ProfilePhotoViewerRules.GalleryPhoto photo) {
            if (!isAdded() || binding == null) {
                return;
            }
            long generation = loadState.beginLoad();
            page.profilePhotoProgress.setVisibility(View.VISIBLE);
            page.profilePhotoError.setVisibility(View.GONE);
            page.profilePhotoImage.setVisibility(View.INVISIBLE);
            page.profilePhotoImage.setContentDescription(photoImageDescription(photo));
            Glide.with(ProfilePhotoViewerDialogFragment.this)
                    .load(photo.getUrl())
                    .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                    .fitCenter()
                    .listener(new RequestListener<Drawable>() {
                        @Override
                        public boolean onLoadFailed(
                                @Nullable GlideException error,
                                Object model,
                                Target<Drawable> target,
                                boolean isFirstResource) {
                            if (!isAdded() || binding == null
                                    || !loadState.fail(generation)) {
                                return true;
                            }
                            page.profilePhotoProgress.setVisibility(View.GONE);
                            page.profilePhotoImage.setVisibility(View.GONE);
                            page.profilePhotoError.setVisibility(View.VISIBLE);
                            return true;
                        }

                        @Override
                        public boolean onResourceReady(
                                Drawable resource,
                                Object model,
                                Target<Drawable> target,
                                DataSource dataSource,
                                boolean isFirstResource) {
                            if (!isAdded() || binding == null
                                    || !loadState.succeed(generation)) {
                                // Swallow the result: a stale or torn-down request must not
                                // overwrite the page that replaced it.
                                return true;
                            }
                            page.profilePhotoProgress.setVisibility(View.GONE);
                            page.profilePhotoError.setVisibility(View.GONE);
                            page.profilePhotoImage.setVisibility(View.VISIBLE);
                            return false;
                        }
                    })
                    .into(page.profilePhotoImage);
        }

        public void recycle() {
            loadState.reset();
            boundPhoto = null;
            if (isAdded()) {
                Glide.with(ProfilePhotoViewerDialogFragment.this).clear(page.profilePhotoImage);
            }
        }
    }
}
