package com.nexachat.feature.archive.adapter;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.widget.ImageView;
import androidx.appcompat.content.res.AppCompatResources;
import com.google.android.material.color.MaterialColors;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.signature.ObjectKey;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.media.AttachmentBlurHashRegistry;
import com.nexachat.core.media.BlurHashCache;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.databinding.ItemArchiveMediaBinding;
import java.util.Objects;
import com.nexachat.feature.archive.dto.ArchivePage;
import com.nexachat.feature.archive.model.ArchiveText;
import com.nexachat.feature.archive.viewmodel.ArchiveUiState;
/** Two-column media grid using the same authenticated Glide content path as chat. */
public final class ArchiveMediaAdapter
        extends ListAdapter<ArchivePage.Item, ArchiveMediaAdapter.Holder> {

    private static final Object PAYLOAD_SENDERS = new Object();

    private final Listener listener;
    @Nullable private ArchiveUiState state;

    public ArchiveMediaAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    public void setState(@NonNull ArchiveUiState nextState) {
        ArchiveUiState previous = state;
        state = nextState;
        if (previous != null && !Objects.equals(previous.getSenders(), nextState.getSenders())
                && getItemCount() > 0) {
            notifyItemRangeChanged(0, getItemCount(), PAYLOAD_SENDERS);
        }
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemArchiveMediaBinding binding = ItemArchiveMediaBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(
            @NonNull Holder holder,
            int position,
            @NonNull java.util.List<Object> payloads) {
        if (payloads.contains(PAYLOAD_SENDERS)) {
            ArchiveUiState currentState = state;
            if (currentState == null) {
                return;
            }
            ArchivePage.Item item = getItem(position);
            boolean video = "VIDEO".equals(item.getKind());
            String title = titleOf(holder.binding, item.getAttachment(), video);
            bindSenderDetails(holder.binding, currentState, item, title);
            return;
        }
        super.onBindViewHolder(holder, position, payloads);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        ArchivePage.Item item = getItem(position);
        ArchiveUiState currentState = state;
        if (currentState == null) {
            return;
        }
        ItemArchiveMediaBinding binding = holder.binding;
        ArchivePage.Attachment attachment = item.getAttachment();
        String kind = item.getKind();
        boolean video = "VIDEO".equals(kind);
        String title = titleOf(binding, attachment, video);
        binding.archiveMediaTitle.setText(title);
        binding.archiveMediaKind.setText(R.string.archive_kind_video);
        binding.archiveMediaKind.setVisibility(video ? View.VISIBLE : View.GONE);
        bindSenderDetails(binding, currentState, item, title);
        binding.archiveMediaOptions.setContentDescription(
                binding.getRoot().getContext().getString(R.string.archive_item_options_for, title));
        bindThumbnail(binding, attachment);
        binding.getRoot().setOnClickListener(view -> listener.onOpen(item));
        binding.archiveMediaOptions.setOnClickListener(view -> listener.onOptions(item, view));
    }

    @NonNull
    private static String titleOf(
            @NonNull ItemArchiveMediaBinding binding,
            @Nullable ArchivePage.Attachment attachment,
            boolean video) {
        if (attachment == null || isBlank(attachment.getFileName())) {
            return binding.getRoot().getContext().getString(
                    video ? R.string.archive_kind_video : R.string.archive_tab_media);
        }
        return attachment.getFileName();
    }

    private static void bindSenderDetails(
            @NonNull ItemArchiveMediaBinding binding,
            @NonNull ArchiveUiState currentState,
            @NonNull ArchivePage.Item item,
            @NonNull String title) {
        binding.archiveMediaDetails.setText(
                ArchiveText.details(binding.getRoot().getContext(), currentState, item));
        binding.getRoot().setContentDescription(ArchiveText.accessibilityDescription(
                binding.getRoot().getContext(), currentState, title, item));
    }

    private static void bindThumbnail(
            @NonNull ItemArchiveMediaBinding binding,
            @Nullable ArchivePage.Attachment attachment) {
        if (attachment == null) {
            Glide.with(binding.archiveThumbnail).clear(binding.archiveThumbnail);
            showTintedImagePlaceholder(binding.archiveThumbnail);
            return;
        }
        AttachmentBlurHashRegistry.remember(attachment.getId(), attachment.getBlurHash());
        long blurToken = BlurHashCache.beginRequest(binding.archiveThumbnail);
        Drawable placeholder = BlurHashCache.peek(attachment.getBlurHash());
        AttachmentDto dto = new AttachmentDto(
                attachment.getId(),
                null,
                attachment.getFileName(),
                attachment.getMimeType(),
                attachment.getSizeBytes(),
                attachment.getWidth(),
                attachment.getHeight(),
                attachment.getDurationMs(),
                null,
                attachment.getBlurHash());
        String url = dto.contentUrl();
        String absoluteUrl = AppConfig.absoluteMediaUrl(url);
        if (absoluteUrl == null) {
            // No url, or an absolute URL off the API origin: placeholder only.
            Glide.with(binding.archiveThumbnail).clear(binding.archiveThumbnail);
            binding.archiveThumbnail.setImageDrawable(placeholder);
            if (placeholder == null && attachment.getBlurHash() != null) {
                BlurHashCache.loadWithKeyedToken(
                        binding.archiveThumbnail, attachment.getBlurHash(), blurToken);
            }
            return;
        }
        Glide.with(binding.archiveThumbnail)
                .load(absoluteUrl)
                // Archive attachments are decrypted private media: never write plaintext
                // thumbnails into the Glide disk cache (audit M-06).
                .diskCacheStrategy(DiskCacheStrategy.NONE)
                .signature(new ObjectKey(thumbnailKey(attachment, absoluteUrl)))
                .centerCrop()
                .placeholder(placeholder)
                .error(tintedImagePlaceholder(binding.archiveThumbnail))
                .listener(new RequestListener<>() {
                    @Override
                    public boolean onLoadFailed(
                            @Nullable GlideException e,
                            Object model,
                            @NonNull Target<Drawable> target,
                            boolean isFirstResource) {
                        return false;
                    }

                    @Override
                    public boolean onResourceReady(
                            @NonNull Drawable resource,
                            Object model,
                            @NonNull Target<Drawable> target,
                            @NonNull DataSource dataSource,
                            boolean isFirstResource) {
                        BlurHashCache.markFullResReady(binding.archiveThumbnail, blurToken);
                        return false;
                    }
                })
                .into(binding.archiveThumbnail);
        if (placeholder == null && attachment.getBlurHash() != null) {
            BlurHashCache.loadWithKeyedToken(
                    binding.archiveThumbnail, attachment.getBlurHash(), blurToken);
        }
    }

    /**
     * Cache key for one grid thumbnail: the attachment id plus its size, so a re-uploaded
     * attachment misses instead of showing the replaced file. The URL is a content path
     * on the API origin, never a bearer token, so no credential ever reaches the cache key.
     */
    @NonNull
    private static String thumbnailKey(
            @NonNull ArchivePage.Attachment attachment,
            @NonNull String absoluteUrl) {
        String id = attachment.getId();
        Long size = attachment.getSizeBytes();
        return (id == null ? absoluteUrl : id) + "|" + (size == null ? 0L : size);
    }

    private static void showTintedImagePlaceholder(@NonNull ImageView target) {
        target.setImageDrawable(tintedImagePlaceholder(target));
    }

    @NonNull
    private static Drawable tintedImagePlaceholder(@NonNull ImageView target) {
        Drawable drawable = AppCompatResources.getDrawable(target.getContext(), R.drawable.ic_image);
        Objects.requireNonNull(drawable, "ic_image");
        drawable = drawable.mutate();
        int tint = MaterialColors.getColor(
                target, com.google.android.material.R.attr.colorOnSurfaceVariant);
        drawable.setTint(tint);
        return drawable;
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    private static final DiffUtil.ItemCallback<ArchivePage.Item> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull ArchivePage.Item oldItem,
                        @NonNull ArchivePage.Item newItem) {
                    return oldItem.stableKey().equals(newItem.stableKey());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull ArchivePage.Item oldItem,
                        @NonNull ArchivePage.Item newItem) {
                    return oldItem.equals(newItem);
                }
            };

    public interface Listener {
        void onOpen(@NonNull ArchivePage.Item item);

        void onOptions(@NonNull ArchivePage.Item item, @NonNull View anchor);
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        private final ItemArchiveMediaBinding binding;

        public Holder(ItemArchiveMediaBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
