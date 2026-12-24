package com.nexachat.feature.feed.model;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.widget.ImageView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LifecycleOwner;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.network.dto.PersonalWallpaperDto;
import com.nexachat.feature.chat.model.WallpaperCatalog;
import com.nexachat.feature.feed.viewmodel.PersonalWallpaperViewModel.State;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import com.nexachat.feature.feed.viewmodel.PersonalWallpaperViewModel;
public final class PersonalWallpaperEditor {
    private final PersonalWallpaperViewModel model;
    private final ImageView layer;
    private final Context context;
    private final ViewDialogTracker dialogs = new ViewDialogTracker();
    private final SerialDisposable conversion = new SerialDisposable();
    private State picking;
    private PendingPick pendingPick;
    private Runnable pendingOpen;
    private String painted;
    private long renderedEpoch = Long.MIN_VALUE;
    private boolean requested;

    /** The revision a system picker was opened against, kept across activity recreation. */
    public record PendingPick(long epoch, String revision) {
        @Nullable public static PendingPick fromSaved(long epoch, @Nullable String revision) {
            if (epoch == Long.MIN_VALUE || revision == null || revision.isBlank()) return null;
            return new PendingPick(epoch, revision);
        }

        public State source() {
            return new State(epoch, new PersonalWallpaperDto(revision, null, null), false, false, false);
        }
    }

    public PersonalWallpaperEditor(PersonalWallpaperViewModel model, ImageView layer, LifecycleOwner owner) {
        this.model = model;
        this.layer = layer;
        this.context = layer.getContext();
        model.state().observe(owner, this::render);
    }

    private static void draw(ImageView target, String key, String photo) {
        Glide.with(target).clear(target);
        target.setImageDrawable(null);
        var preset = WallpaperCatalog.byKey(key);
        if (preset != null) {
            target.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TL_BR, preset.colors));
        } else if (photo != null && photo.length() <= 700000) {
            try {
                Glide.with(target).asBitmap().load(Base64.getDecoder().decode(photo))
                        .skipMemoryCache(true).diskCacheStrategy(DiskCacheStrategy.NONE)
                        .downsample(DownsampleStrategy.AT_MOST).into(target);
            } catch (IllegalArgumentException invalid) {
                target.setImageDrawable(null);
            }
        }
    }

    private void render(State state) {
        boolean hadEpoch = renderedEpoch != Long.MIN_VALUE;
        if (state == null || state.epoch() != renderedEpoch) {
            renderedEpoch = state == null ? Long.MIN_VALUE : state.epoch();
            // The first loaded state after a process-death restore must not dismiss
            // the preview opened from the restored picker result.
            if (hadEpoch || state == null) {
                dialogs.dismissAll();
                picking = null;
                pendingOpen = null;
                painted = null;
                requested = false;
                conversion.set(null);
                draw(layer, null, null);
            }
            if (state == null) return;
        }
        if (state.value() != null && !java.util.Objects.equals(painted, state.value().revision)) {
            painted = state.value().revision;
            draw(layer, state.value().preset, state.value().photo);
        }
        if (!state.busy() && requested) {
            requested = false;
            if (state.conflict() || state.failed()) {
                toast(state.conflict() ? R.string.feed_wallpaper_conflict : R.string.feed_wallpaper_failed);
                if (state.conflict()) model.refresh();
            }
        }
        if (!state.busy() && pendingOpen != null) {
            if (state.value() != null && !state.failed() && !state.conflict()) {
                Runnable next = pendingOpen;
                pendingOpen = null;
                open(next);
                return;
            }
            if (state.failed() || state.conflict()) pendingOpen = null;
        }
    }

    public void open(Runnable pick) {
        State state = model.state().getValue();
        if (state == null || state.busy() || state.value() == null || state.conflict()) {
            pendingOpen = pick;
            toast(R.string.feed_wallpaper_loading);
            requested = true;
            model.refresh();
            return;
        }
        var choices = new java.util.ArrayList<String>();
        choices.add(context.getString(R.string.feed_wallpaper_photo));
        for (var preset : WallpaperCatalog.PRESETS) {
            choices.add((preset.key.equals(state.value().preset) ? "✓  " : "") + context.getString(preset.nameRes));
        }
        if (state.value().photo != null || state.value().preset != null) choices.add(context.getString(R.string.feed_wallpaper_remove));
        dialogs.track(new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.feed_wallpaper)
                .setItems(choices.toArray(new String[0]), (dialog, index) -> {
                    if (index == 0) {
                        picking = state;
                        String revision = state.value().revision;
                        pendingPick = revision == null ? null : new PendingPick(state.epoch(), revision);
                        pick.run();
                    } else {
                        String key = index <= WallpaperCatalog.PRESETS.size()
                                ? WallpaperCatalog.PRESETS.get(index - 1).key : null;
                        preview(state, key, null);
                    }
                }).setNegativeButton(R.string.action_cancel, null).show());
    }

    public void selected(Uri uri) {
        State restoredSource = picking;
        if (restoredSource == null && pendingPick != null) restoredSource = pendingPick.source();
        State source = restoredSource;
        picking = null;
        pendingPick = null;
        if (uri == null || source == null) return;
        Context app = context.getApplicationContext();
        conversion.set(Single.fromCallable(() -> jpeg(app, uri)).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(photo -> preview(source, null, photo), error -> toast(R.string.feed_wallpaper_failed)));
    }

    private static String jpeg(Context app, Uri uri) throws Exception {
        if (!"content".equals(uri.getScheme())) throw new IOException("Unsupported source");
        var loader = Glide.with(app);
        var task = loader.asBitmap().load(uri).diskCacheStrategy(DiskCacheStrategy.NONE)
                .skipMemoryCache(true).downsample(DownsampleStrategy.AT_MOST).submit(1024, 1024);
        try {
            Bitmap bitmap = task.get();
            for (int quality : new int[]{86, 72, 60}) {
                var out = new ByteArrayOutputStream();
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= 524288)
                    return Base64.getEncoder().encodeToString(out.toByteArray());
            }
            throw new IOException("Image too large");
        } finally {
            loader.clear(task);
        }
    }

    public long pendingPickEpoch() {
        return pendingPick == null ? Long.MIN_VALUE : pendingPick.epoch();
    }

    @Nullable public String pendingPickRevision() {
        return pendingPick == null ? null : pendingPick.revision();
    }

    public void restorePendingPick(long epoch, @Nullable String revision) {
        pendingPick = PendingPick.fromSaved(epoch, revision);
    }

    private void preview(State source, String key, String photo) {
        boolean remove = key == null && photo == null;
        var builder = new MaterialAlertDialogBuilder(context)
                .setTitle(remove ? R.string.feed_wallpaper_remove : R.string.feed_wallpaper)
                .setMessage(remove ? R.string.feed_wallpaper_remove_info : R.string.feed_wallpaper_info)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(remove ? R.string.feed_wallpaper_remove : R.string.feed_wallpaper_sync,
                        (d, which) -> { requested = true; model.save(source, key, photo); });
        if (!remove) {
            var image = new ImageView(context);
            image.setMinimumHeight((int) (context.getResources().getDisplayMetrics().density * 144));
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setAdjustViewBounds(true);
            image.setMaxHeight((int) (context.getResources().getDisplayMetrics().density * 200));
            draw(image, key, photo);
            builder.setView(image);
        }
        dialogs.track(builder.show());
    }

    private void toast(int message) { Toast.makeText(context, message, Toast.LENGTH_LONG).show(); }

    public void dispose() {
        conversion.dispose();
        pendingPick = null;
        pendingOpen = null;
        dialogs.dismissAll();
        Glide.with(context.getApplicationContext()).clear(layer);
    }
}
