package com.nexachat.feature.feed.repository;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import com.nexachat.feature.feed.model.ComposePreviewSizing;
/**
 * Reads a picked image's header-only dimensions and EXIF orientation without decoding pixels.
 * Intended to run off the main thread; streams are always closed and any failure falls back to
 * {@link ComposePreviewSizing.SourceSize#UNKNOWN} so the preview can still load bounded.
 */
@SuppressLint("ExifInterface")
public final class ComposePreviewImageSource {

    private ComposePreviewImageSource() { }

    @NonNull
    public static ComposePreviewSizing.SourceSize read(@NonNull Context context, @NonNull Uri uri) {
        ContentResolver resolver = context.getContentResolver();
        int width;
        int height;
        try (InputStream stream = open(resolver, uri)) {
            if (stream == null) {
                return ComposePreviewSizing.SourceSize.UNKNOWN;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(stream, null, bounds);
            width = bounds.outWidth;
            height = bounds.outHeight;
        } catch (IOException | RuntimeException ignored) {
            return ComposePreviewSizing.SourceSize.UNKNOWN;
        }
        if (width <= 0 || height <= 0) {
            return ComposePreviewSizing.SourceSize.UNKNOWN;
        }
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream stream = open(resolver, uri)) {
            if (stream != null) {
                int value = new ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (value >= ExifInterface.ORIENTATION_NORMAL
                        && value <= ExifInterface.ORIENTATION_ROTATE_270) {
                    orientation = value;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Orientation stays normal; the bounds are still usable.
        }
        return new ComposePreviewSizing.SourceSize(width, height, orientation);
    }

    @Nullable
    private static InputStream open(ContentResolver resolver, Uri uri) throws IOException {
        InputStream stream = resolver.openInputStream(uri);
        return stream == null ? null : new BufferedInputStream(stream);
    }
}
