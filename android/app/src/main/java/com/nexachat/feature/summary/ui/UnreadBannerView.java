package com.nexachat.feature.summary.ui;

import android.content.Context; import android.util.AttributeSet; import android.view.LayoutInflater; import android.widget.FrameLayout; import android.widget.TextView; import androidx.annotation.NonNull; import androidx.annotation.Nullable; import com.nexachat.R; import com.nexachat.databinding.IncludeUnreadBannerBinding;

/** ViewBinding wrapper for the unread-summary banner include. */
public final class UnreadBannerView extends FrameLayout {
    private IncludeUnreadBannerBinding binding;

    public UnreadBannerView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        binding = IncludeUnreadBannerBinding.inflate(LayoutInflater.from(context), this, true);
    }

    public void bind(int count, @NonNull Runnable onSummarize, @NonNull Runnable onDismiss) {
        if (binding == null) {
            binding = IncludeUnreadBannerBinding.inflate(LayoutInflater.from(getContext()), this, true);
        }
        CharSequence bannerText =
                com.nexachat.res.QuantityStrings.unreadBanner(getResources(), count);
        binding.unreadBannerText.setText(bannerText);
        // The banner card is the tap target (summarize), so it carries the
        // count text as its own name — the child text is invisible to a flat
        // dump that flags the clickable node (#254).
        setContentDescription(bannerText);
        setOnClickListener(v -> onSummarize.run());
        binding.dismissUnreadBanner.setOnClickListener(v -> onDismiss.run());
    }
}
