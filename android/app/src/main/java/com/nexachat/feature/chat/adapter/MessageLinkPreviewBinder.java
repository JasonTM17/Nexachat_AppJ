package com.nexachat.feature.chat.adapter;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.nexachat.R;
import com.nexachat.core.network.dto.LinkPreviewDto;
import com.nexachat.core.ui.MessageUiRules;
import com.nexachat.data.ChatMessage;
import com.nexachat.feature.chat.SharedContent;
import com.nexachat.feature.chat.link.LinkPreviewImagePolicy;
import com.nexachat.feature.chat.link.LinkPreviewRepository;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.Disposable;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import okhttp3.HttpUrl;

/** Owns link preview requests and rendering, including cleanup when a row is rebound. */
final class MessageLinkPreviewBinder {
    private final BiFunction<Context, Boolean, int[]> paletteFor;
    private final BiConsumer<View, ChatMessage> forwardLongPress;
    @Nullable private LinkPreviewRepository linkPreviewRepository;

    MessageLinkPreviewBinder(BiFunction<Context, Boolean, int[]> paletteFor,
                             BiConsumer<View, ChatMessage> forwardLongPress) {
        this.paletteFor = paletteFor;
        this.forwardLongPress = forwardLongPress;
    }

    void setRepository(@Nullable LinkPreviewRepository repository) {
        linkPreviewRepository = repository;
    }

    void bind(@NonNull View root, @NonNull ChatMessage message) {
        View existingCard = root.findViewById(R.id.linkPreviewCard);
        LinkPreviewBindingState state = linkPreviewBindingState(root);
        if (state.disposable != null) {
            state.disposable.dispose();
            state.disposable = null;
        }
        state.boundUrl = null;

        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        MessageContentKind kind = MessageViewTypeMapper.resolveContentKind(message);
        String raw = message.getContent();
        if (linkPreviewRepository == null || kind != MessageContentKind.TEXT
                || tombstone || message.isEncrypted() || message.isDecryptFailed()
                || raw == null || SharedContent.parse(raw) != null
                || raw.startsWith("CALL|")) {
            if (existingCard != null) existingCard.setVisibility(View.GONE);
            return;
        }
        String extractedUrl = LinkPreviewRepository.extractFirstHttpUrl(raw);
        if (extractedUrl == null) {
            if (existingCard != null) existingCard.setVisibility(View.GONE);
            return;
        }
        state.boundUrl = extractedUrl;
        java.util.Optional<LinkPreviewDto> cached = linkPreviewRepository.peekCached(extractedUrl);
        if (cached != null) {
            if (cached.isPresent()) {
                View card = existingCard != null ? existingCard : MessageBubbleBinder.inflateStub(root, R.id.linkPreviewStub);
                if (card != null) {
                    renderLinkPreviewCard(root, card, cached.get(), extractedUrl, message);
                }
            } else if (existingCard != null) {
                existingCard.setVisibility(View.GONE);
            }
            return;
        }
        if (existingCard != null) {
            existingCard.setVisibility(View.GONE);
        }
        final String targetUrl = extractedUrl;
        state.disposable = linkPreviewRepository.fetchPreview(targetUrl)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(opt -> {
                    if (!targetUrl.equals(state.boundUrl) || !root.isAttachedToWindow()) {
                        return;
                    }
                    View card = root.findViewById(R.id.linkPreviewCard);
                    if (opt.isPresent()) {
                        if (card == null) {
                            card = MessageBubbleBinder.inflateStub(root, R.id.linkPreviewStub);
                        }
                        if (card != null) {
                            renderLinkPreviewCard(root, card, opt.get(), targetUrl, message);
                        }
                    } else if (card != null) {
                        card.setVisibility(View.GONE);
                    }
                }, ignored -> {});
    }

    private void renderLinkPreviewCard(
            @NonNull View root,
            @NonNull View card,
            @NonNull LinkPreviewDto preview,
            @NonNull String fallbackUrl,
            @NonNull ChatMessage message) {
        card.setVisibility(View.VISIBLE);
        Context context = root.getContext();
        int[] palette = paletteFor.apply(context, message.getMine());
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(card.getResources().getDimension(R.dimen.corner_lg));
        background.setColor(palette[0]);
        card.setBackground(background);

        ImageView image = card.findViewById(R.id.linkPreviewImage);
        View imageFrame = card.findViewById(R.id.linkPreviewImageFrame);
        TextView loadImage = card.findViewById(R.id.linkPreviewLoadImage);
        TextView site = card.findViewById(R.id.linkPreviewSite);
        TextView title = card.findViewById(R.id.linkPreviewTitle);
        TextView description = card.findViewById(R.id.linkPreviewDescription);
        TextView urlView = card.findViewById(R.id.linkPreviewUrl);

        String imageUrl = LinkPreviewRepository.normalizeExternalHttpUrl(preview.imageUrl);
        bindLinkPreviewImage(image, imageFrame, loadImage, imageUrl);
        if (site != null) {
            if (preview.siteName != null && !preview.siteName.isBlank()) {
                site.setVisibility(View.VISIBLE);
                site.setText(preview.siteName);
                site.setTextColor(palette[1]);
            } else {
                site.setVisibility(View.GONE);
            }
        }
        String resolvedUrl = LinkPreviewRepository.normalizeExternalHttpUrl(
                preview.url != null ? preview.url : fallbackUrl);
        if (resolvedUrl == null) {
            resolvedUrl = fallbackUrl;
        }
        HttpUrl parsedUrl = HttpUrl.parse(resolvedUrl);
        String hostLabel = parsedUrl != null ? parsedUrl.host() : resolvedUrl;

        if (title != null) {
            String titleText = (preview.title != null && !preview.title.isBlank())
                    ? preview.title
                    : hostLabel;
            title.setText(titleText);
            title.setTextColor(palette[2]);
        }
        if (description != null) {
            if (preview.description != null && !preview.description.isBlank()) {
                description.setVisibility(View.VISIBLE);
                description.setText(preview.description);
                description.setTextColor(palette[2]);
            } else {
                description.setVisibility(View.GONE);
            }
        }
        if (urlView != null) {
            urlView.setText(hostLabel);
            urlView.setTextColor(palette[1]);
        }

        final String clickUrl = resolvedUrl;
        card.setOnClickListener(v -> {
            String safeUrl = LinkPreviewRepository.normalizeExternalHttpUrl(clickUrl);
            if (safeUrl == null) return;
            try {
                v.getContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)));
            } catch (ActivityNotFoundException ignored) {
                // Device has no browser installed.
            }
        });
        forwardLongPress.accept(card, message);
    }

    /**
     * Loads a preview image only from the API origin. Any other external image shows a
     * tap-to-load control naming its host; the request is issued only from the click
     * listener, so simply viewing a message leaks nothing to third-party hosts.
     */
    private static void bindLinkPreviewImage(
            @Nullable ImageView image,
            @Nullable View imageFrame,
            @Nullable TextView loadImage,
            @Nullable String imageUrl) {
        if (image == null) {
            if (imageFrame != null) imageFrame.setVisibility(View.GONE);
            return;
        }
        Glide.with(image).clear(image);
        image.setImageDrawable(null);
        image.setVisibility(View.GONE);
        if (loadImage != null) {
            loadImage.setOnClickListener(null);
            loadImage.setVisibility(View.GONE);
        }
        if (imageFrame != null) imageFrame.setVisibility(View.GONE);
        if (imageUrl == null) {
            return;
        }
        LinkPreviewImagePolicy.Mode mode = LinkPreviewImagePolicy.modeFor(imageUrl);
        if (mode == LinkPreviewImagePolicy.Mode.NONE) {
            return;
        }
        if (imageFrame != null) imageFrame.setVisibility(View.VISIBLE);
        if (mode == LinkPreviewImagePolicy.Mode.AUTO) {
            loadLinkPreviewImage(image, null, imageUrl);
            return;
        }
        if (loadImage == null) {
            // Without a tap target, never fall back to an automatic third-party request.
            if (imageFrame != null) imageFrame.setVisibility(View.GONE);
            return;
        }
        loadImage.setText(image.getContext().getString(
                R.string.link_preview_load_image_from,
                LinkPreviewImagePolicy.hostLabel(imageUrl)));
        loadImage.setVisibility(View.VISIBLE);
        loadImage.setOnClickListener(v -> {
            loadImage.setVisibility(View.GONE);
            loadLinkPreviewImage(image, loadImage, imageUrl);
        });
    }

    private static void loadLinkPreviewImage(
            @NonNull ImageView image,
            @Nullable TextView retryButton,
            @NonNull String imageUrl) {
        image.setVisibility(View.VISIBLE);
        RequestListener<Drawable> listener = new RequestListener<>() {
            @Override
            public boolean onLoadFailed(
                    @Nullable GlideException exception,
                    Object model,
                    @NonNull Target<Drawable> requestTarget,
                    boolean firstResource) {
                image.setVisibility(View.GONE);
                if (retryButton != null) {
                    retryButton.setVisibility(View.VISIBLE);
                }
                return false;
            }

            @Override
            public boolean onResourceReady(
                    @NonNull Drawable resource,
                    Object model,
                    @NonNull Target<Drawable> requestTarget,
                    @NonNull DataSource dataSource,
                    boolean firstResource) {
                return false;
            }
        };
        Glide.with(image)
                .load(imageUrl)
                .centerCrop()
                // Preview images can be unique per message; keep them out of disk cache.
                .diskCacheStrategy(DiskCacheStrategy.NONE)
                .listener(listener)
                .into(image);
    }

    @NonNull
    private static LinkPreviewBindingState linkPreviewBindingState(@NonNull View root) {
        View target = root.findViewById(R.id.bubbleContainer);
        if (target == null) {
            target = root;
        }
        Object existing = target.getTag();
        if (existing instanceof LinkPreviewBindingState state) {
            return state;
        }
        LinkPreviewBindingState created = new LinkPreviewBindingState();
        target.setTag(created);
        return created;
    }

    private static final class LinkPreviewBindingState {
        @Nullable String boundUrl;
        @Nullable Disposable disposable;
    }
}
