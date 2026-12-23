package com.nexachat.core.ui.components;

import android.content.Context;
import android.graphics.Outline;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewOutlineProvider;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;
import com.bumptech.glide.Glide;
import com.nexachat.core.common.AppConfig;

/** A public 3:1 photo. Only resolve paths against the configured API origin. */
public final class ProfileCoverView extends AppCompatImageView {
    public ProfileCoverView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.CENTER_CROP);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline out) {
                out.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        16 * getResources().getDisplayMetrics().density);
            }
        });
        setClipToOutline(true);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(width, resolveSize(width / 3, heightSpec));
    }

    public void bind(@Nullable String path) {
        String url = AppConfig.absoluteMediaUrl(path);
        Glide.with(this).clear(this);
        setImageDrawable(null);
        setVisibility(url == null ? GONE : VISIBLE);
        if (url != null) Glide.with(this).load(url).centerCrop().into(this);
    }
}
