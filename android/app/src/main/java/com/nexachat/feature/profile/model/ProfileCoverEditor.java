package com.nexachat.feature.profile.model;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.view.View;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.Lifecycle;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.ui.components.ProfileCoverView;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import com.nexachat.feature.profile.viewmodel.ProfileViewModel;
/** Stages a local crop. Only an explicit confirmation sends the displayed photo. */
public final class ProfileCoverEditor {
    private final SerialDisposable loading = new SerialDisposable();
    private final ViewDialogTracker dialogs;
    private final ProfileViewModel model;
    private String pickingFor;

    public ProfileCoverEditor(ViewDialogTracker dialogs, ProfileViewModel model) {
        this.dialogs = dialogs;
        this.model = model;
    }

    @Nullable public String pendingOwner() {
        return pickingFor;
    }

    public void restorePendingOwner(@Nullable String owner) {
        if (owner != null && !owner.isBlank()) pickingFor = owner;
    }

    public void menu(Context context, String owner, boolean hasPhoto, Runnable launch) {
        Runnable pick = () -> {
            pickingFor = owner;
            launch.run();
        };
        if (!hasPhoto) {
            pick.run();
            return;
        }
        String[] labels = {context.getString(R.string.profile_cover_choose),
                context.getString(R.string.profile_cover_remove)};
        dialogs.track(new MaterialAlertDialogBuilder(context).setTitle(R.string.profile_cover)
                .setItems(labels, (dialog, index) -> {
                    if (index == 0) pick.run();
                    else dialogs.track(new MaterialAlertDialogBuilder(context)
                            .setMessage(R.string.profile_cover_remove_prompt)
                            .setNegativeButton(R.string.action_cancel, null)
                            .setPositiveButton(R.string.profile_cover_remove,
                                    (confirmation, which) -> model.saveCover(owner, null)).show());
                }).show());
    }

    private static byte[] crop(Context app, Uri uri) throws Exception {
        if (!"content".equals(uri.getScheme())) throw new IOException("Unsupported image source");
        var manager = Glide.with(app);
        var task = manager.asBitmap().load(uri).diskCacheStrategy(DiskCacheStrategy.NONE)
                .skipMemoryCache(true).centerCrop()
                .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.AT_MOST).submit(1440, 480);
        try {
            Bitmap image = task.get();
            var out = new ByteArrayOutputStream();
            if (!image.compress(Bitmap.CompressFormat.JPEG, 88, out) || out.size() > 2 * 1024 * 1024) {
                throw new IOException("Invalid cover");
            }
            return out.toByteArray();
        } finally {
            manager.clear(task);
        }
    }

    private record Prepared(byte[] bytes, Bitmap preview) {}

    private static Prepared prepare(Context app, Uri uri) throws Exception {
        byte[] bytes = crop(app, uri);
        Bitmap image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (image == null) throw new IOException("Preview failed");
        return new Prepared(bytes, image);
    }

    public void selected(Context context, Uri uri, Lifecycle lifecycle) {
        String owner = pickingFor;
        pickingFor = null;
        if (uri == null || owner == null) return;
        Context app = context.getApplicationContext();
        ProfileCoverView preview = new ProfileCoverView(context, null);
        // The dialog message already describes the photo: keep the preview
        // decorative so TalkBack reads it once, and mirror the description onto
        // the image so flat API 36 dumps do not report an unnamed image.
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        preview.setContentDescription(context.getString(R.string.profile_cover_public));
        AlertDialog dialog = dialogs.track(new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.profile_cover)
                .setMessage(R.string.profile_cover_public)
                .setView(preview)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.profile_cover_publish, null).show());
        var publish = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        publish.setEnabled(false);
        dialog.setOnDismissListener(d -> {
            loading.set(null);
            Glide.with(app).clear(preview);
        });
        loading.set(Single.fromCallable(() -> prepare(app, uri))
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(bytes -> {
                    if (!dialog.isShowing() || lifecycle.getCurrentState() == Lifecycle.State.DESTROYED) return;
                    preview.setImageBitmap(bytes.preview());
                    publish.setEnabled(true);
                    publish.setOnClickListener(v -> {
                        model.saveCover(owner, bytes.bytes());
                        dialog.dismiss();
                    });
                }, error -> {
                    if (dialog.isShowing()) {
                        dialog.dismiss();
                        Toast.makeText(app, R.string.profile_cover_failed, Toast.LENGTH_LONG).show();
                    }
                }));
    }

    public void dispose() {
        loading.dispose();
        pickingFor = null;
    }
}
