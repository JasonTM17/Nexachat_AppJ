package com.nexachat.core.ui.components;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.ColorInt;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.policy.AvatarInitialsSizing;
import com.nexachat.core.ui.policy.MessageUiRules;
import java.util.Objects;
/**
 * Circular Android View avatar with an initials fallback, Glide image loading, and presence status dot.
 */
public class AvatarView extends FrameLayout {

    private final TextView initialsView;
    private final ImageView imageView;
    private final View statusDotView;
    private final GradientDrawable avatarCircleDrawable;
    private String displayName = "";
    @Nullable private Boolean onlineStatus = null;
    private boolean showStoryRing = false;
    private int avatarInsetPx;
    private boolean avatarInitialized;
    private boolean clickRippleApplied;

    public AvatarView(Context context) {
        this(context, null);
    }

    public AvatarView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        avatarCircleDrawable = new GradientDrawable();
        avatarCircleDrawable.setShape(GradientDrawable.OVAL);
        setBackground(avatarCircleDrawable);

        initialsView = new TextView(context);
        initialsView.setGravity(Gravity.CENTER);
        initialsView.setMaxLines(1);
        initialsView.setEllipsize(TextUtils.TruncateAt.END);
        Typeface inter = ResourcesCompat.getFont(context, R.font.inter);
        initialsView.setTypeface(inter != null
                ? Typeface.create(inter, Typeface.BOLD) : Typeface.DEFAULT_BOLD);
        initialsView.setIncludeFontPadding(false);
        // Decoration: the avatar container's own content description carries
        // the accessible name, so the raw initial would only be announced twice.
        initialsView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(initialsView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        imageView = new ImageView(context);
        imageView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageView.setVisibility(GONE);
        // Decoration for a11y services: the container's description is the
        // announcement. Flat uiautomator dumps still surface this view (API 36
        // keeps importantForAccessibility="no" nodes in the dump and carries no
        // marker for them), so setName() keeps its description in sync to keep
        // the sweep oracle reading a label, never an unnamed image (#254).
        imageView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(imageView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        statusDotView = new View(context);
        statusDotView.setVisibility(GONE);
        // The presence dot is color-only; the surrounding text carries the state.
        statusDotView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int dotPx = dpToPx(AvatarPresenceDotRules.MIN_DOT_DP);
        LayoutParams dotLp = new LayoutParams(dotPx, dotPx, Gravity.BOTTOM | Gravity.END);
        addView(statusDotView, dotLp);
        avatarInitialized = true;
        // XML android:clickable is parsed by View's constructor before fields exist,
        // so apply the press ripple once the avatar has finished initializing.
        syncClickRipple(isClickable());
    }

    @Override
    public void setClickable(boolean clickable) {
        super.setClickable(clickable);
        if (avatarInitialized) {
            syncClickRipple(clickable);
        }
    }

    /**
     * Clickable avatars keep their oval background, so the press state is a
     * foreground borderless ripple layered over the circle. Non-clickable
     * avatars never receive a foreground and render exactly as before.
     */
    private void syncClickRipple(boolean clickable) {
        if (clickable) {
            if (getForeground() != null) {
                return;
            }
            TypedValue ripple = new TypedValue();
            if (!getContext().getTheme().resolveAttribute(
                    android.R.attr.selectableItemBackgroundBorderless, ripple, true)
                    || ripple.resourceId == 0) {
                return;
            }
            setForeground(ContextCompat.getDrawable(getContext(), ripple.resourceId));
            clickRippleApplied = true;
        } else if (clickRippleApplied) {
            setForeground(null);
            clickRippleApplied = false;
        }
    }

    public void setName(String name) {
        displayName = name == null ? "" : name;
        setContentDescription(displayName);
        imageView.setContentDescription(displayName);
        applyColors();
        initialsView.setText(MessageUiRules.extractInitials(displayName));
        if (getWidth() > 0 && getHeight() > 0) {
            onSizeChanged(getWidth(), getHeight(), getWidth(), getHeight());
        }
    }

    public void setAvatarUrl(@Nullable String avatarUrl) {
        String absolute = AppConfig.absoluteMediaUrl(avatarUrl);
        if (absolute == null) {
            // Blank, or an absolute URL off the API origin: drop the in-flight request and
            // the photo this view was showing, then fall back to initials. This is the
            // placeholder path, not a rebind: a rebind is handled by Glide replacing the
            // target itself.
            Glide.with(this).clear(imageView);
            imageView.setImageDrawable(null);
            imageView.setVisibility(GONE);
            initialsView.setVisibility(VISIBLE);
            return;
        }
        initialsView.setVisibility(VISIBLE);
        imageView.setVisibility(VISIBLE);
        // The model string is the cache key: the API origin URL, never a bearer token,
        // so the same avatar is decoded once and served from the Glide memory and disk
        // caches on every later bind.
        var request = Glide.with(this)
                .load(absolute)
                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC);
        if (AvatarPhotoLoadingRules.useCircleCropForPhotoUrl(avatarUrl)) {
            request = request.circleCrop();
        } else {
            request = request.centerCrop();
        }
        request.into(imageView);
    }

    public void setOnlineStatus(@Nullable Boolean online) {
        if (Objects.equals(onlineStatus, online)) return;
        this.onlineStatus = online;
        updateStatusDot();
    }

    /** Insets the painted circle inside outer touch bounds while preserving the tap area. */
    public void setAvatarInsetDp(int insetDp) {
        int nextInset = insetDp <= 0 ? 0 : dpToPx(insetDp);
        if (nextInset == avatarInsetPx) {
            return;
        }
        avatarInsetPx = nextInset;
        setPadding(avatarInsetPx, avatarInsetPx, avatarInsetPx, avatarInsetPx);
        setBackground(avatarInsetPx > 0
                ? new InsetDrawable(avatarCircleDrawable, avatarInsetPx)
                : avatarCircleDrawable);
        if (getWidth() > 0 && getHeight() > 0) {
            onSizeChanged(getWidth(), getHeight(), getWidth(), getHeight());
        }
    }

    public void setShowStoryRing(boolean showRing) {
        if (this.showStoryRing == showRing) {
            return;
        }
        this.showStoryRing = showRing;
        int ringInset = showRing ? dpToPx(3) : 0;
        applyChildMargin(initialsView, ringInset);
        applyChildMargin(imageView, ringInset);
        applyColors();
        layoutStatusDot();
    }

    private static void applyChildMargin(View child, int marginPx) {
        LayoutParams lp = (LayoutParams) child.getLayoutParams();
        if (lp != null && lp.leftMargin != marginPx) {
            lp.setMargins(marginPx, marginPx, marginPx, marginPx);
            child.setLayoutParams(lp);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int innerW = Math.max(0, w - getPaddingLeft() - getPaddingRight());
        int innerH = Math.max(0, h - getPaddingTop() - getPaddingBottom());
        int diameterPx = Math.min(innerW, innerH);
        float density = getResources().getDisplayMetrics().density;
        float textPx = AvatarInitialsSizing.textSizePx(diameterPx, displayName, density);
        initialsView.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx);
        layoutStatusDot();
    }

    private void layoutStatusDot() {
        int innerW = Math.max(0, getWidth() - getPaddingLeft() - getPaddingRight());
        int innerH = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom());
        int diameterPx = Math.min(innerW, innerH);
        if (diameterPx <= 0) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int dotPx = AvatarPresenceDotRules.dotDiameterPx(diameterPx, density);
        int insetPx = AvatarPresenceDotRules.dotCornerInsetPx(dotPx, density);
        LayoutParams lp = (LayoutParams) statusDotView.getLayoutParams();
        if (lp == null) {
            return;
        }
        lp.width = dotPx;
        lp.height = dotPx;
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.setMarginEnd(insetPx);
        lp.bottomMargin = insetPx;
        statusDotView.setLayoutParams(lp);
    }

    private void updateStatusDot() {
        if (!AvatarPresenceDotRules.shouldShowDot(onlineStatus)) {
            statusDotView.setVisibility(GONE);
            return;
        }
        statusDotView.setVisibility(VISIBLE);
        int fillColor = ContextCompat.getColor(getContext(), R.color.stitch_online_dot);
        int strokeColor = resolveSurfaceColor();
        int strokeWidth = dpToPx(AvatarPresenceDotRules.STROKE_DP);

        GradientDrawable dotDrawable = new GradientDrawable();
        dotDrawable.setShape(GradientDrawable.OVAL);
        dotDrawable.setColor(fillColor);
        dotDrawable.setStroke(strokeWidth, strokeColor);
        statusDotView.setBackground(dotDrawable);
        layoutStatusDot();
    }

    @ColorInt
    private int resolveSurfaceColor() {
        TypedValue value = new TypedValue();
        if (getContext().getTheme().resolveAttribute(com.google.android.material.R.attr.colorSurface, value, true)) {
            if (value.resourceId != 0) {
                return ContextCompat.getColor(getContext(), value.resourceId);
            }
            return value.data;
        }
        return ContextCompat.getColor(getContext(), R.color.colorSurface);
    }

    private int dpToPx(int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }

    private void applyColors() {
        int container = AvatarColors.containerColor(getContext(), displayName);
        int onContainer = AvatarColors.onContainerColor(getContext(), displayName);
        avatarCircleDrawable.setColor(container);
        if (showStoryRing) {
            int strokeWidth = dpToPx(2);
            TypedValue primaryValue = new TypedValue();
            int strokeColor;
            if (getContext().getTheme().resolveAttribute(
                    androidx.appcompat.R.attr.colorPrimary, primaryValue, true)) {
                strokeColor = primaryValue.resourceId != 0
                        ? ContextCompat.getColor(getContext(), primaryValue.resourceId)
                        : primaryValue.data;
            } else {
                strokeColor = ContextCompat.getColor(getContext(), R.color.brand_indigo);
            }
            avatarCircleDrawable.setStroke(strokeWidth, strokeColor);
        } else {
            avatarCircleDrawable.setStroke(0, 0);
        }
        initialsView.setTextColor(onContainer);
    }
}
