package com.nexachat.core.ui.components;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import com.nexachat.R;

/**
 * Centered loading spinner (or animated skeleton rows for feeds/lists) with an optional label.
 */
public class LoadingStateView extends FrameLayout {

    private final LinearLayout column;
    private final View spinnerView;
    private final TextView labelView;
    @Nullable private final View skeletonContainer;
    private boolean skeletonEnabled;
    @Nullable private ObjectAnimator shimmerAnimator;

    public LoadingStateView(Context context) {
        this(context, null);
    }

    public LoadingStateView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        addView(column, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LayoutInflater.from(context).inflate(R.layout.view_loading_state, column, true);
        spinnerView = column.findViewById(R.id.loadingSpinner);
        labelView = column.findViewById(R.id.loadingLabel);
        skeletonContainer = column.findViewById(R.id.loadingSkeletonContainer);
    }

    /** Switches initial loading display between a single spinner and shimmer skeleton rows. */
    public void setSkeletonEnabled(boolean enabled) {
        skeletonEnabled = enabled;
        column.setGravity(enabled ? Gravity.TOP : Gravity.CENTER);
        if (skeletonContainer != null) {
            skeletonContainer.setVisibility(enabled ? VISIBLE : GONE);
        }
        if (spinnerView != null) {
            spinnerView.setVisibility(enabled ? GONE : VISIBLE);
        }
        if (enabled && labelView != null) {
            labelView.setVisibility(GONE);
        }
        updateShimmerAnimation();
    }

    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
        updateShimmerAnimation();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateShimmerAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopShimmer();
        super.onDetachedFromWindow();
    }

    private void updateShimmerAnimation() {
        boolean shouldAnimate = skeletonEnabled
                && skeletonContainer != null
                && getVisibility() == VISIBLE
                && ValueAnimator.areAnimatorsEnabled();
        if (!shouldAnimate) {
            stopShimmer();
            return;
        }
        if (shimmerAnimator == null) {
            shimmerAnimator = ObjectAnimator.ofFloat(skeletonContainer, View.ALPHA, 0.45f, 1.0f);
            shimmerAnimator.setDuration(750L);
            shimmerAnimator.setRepeatMode(ValueAnimator.REVERSE);
            shimmerAnimator.setRepeatCount(ValueAnimator.INFINITE);
            shimmerAnimator.start();
        } else if (!shimmerAnimator.isRunning()) {
            shimmerAnimator.start();
        }
    }

    private void stopShimmer() {
        if (shimmerAnimator != null) {
            shimmerAnimator.cancel();
            shimmerAnimator = null;
        }
        if (skeletonContainer != null) {
            skeletonContainer.setAlpha(1.0f);
        }
    }

    public void setLabel(@Nullable CharSequence label) {
        if (label == null || label.length() == 0 || skeletonEnabled) {
            labelView.setVisibility(GONE);
        } else {
            labelView.setText(label);
            labelView.setVisibility(VISIBLE);
        }
    }
}
