package com.nexachat.feature.chat.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import androidx.fragment.app.Fragment;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.databinding.ItemPendingAttachmentBinding;
import com.nexachat.feature.media.model.PendingAttachment;
import java.util.List;
import java.util.function.Consumer;
import com.nexachat.feature.chat.model.ChatErrorIds;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** Renders only the pending upload area, independent of message list and search state. */
public final class PendingAttachmentBinder {
    private PendingAttachmentBinder() {}

    public static void render(Fragment owner, LinearLayout container, List<PendingAttachment> pending,
            Consumer<String> retry, Consumer<String> remove) {
        Context context = container.getContext();
        container.removeAllViews();
        if (pending.isEmpty()) {
            container.setVisibility(View.GONE);
            return;
        }
        LayoutInflater inflater = LayoutInflater.from(context);
        for (PendingAttachment item : pending) {
            ItemPendingAttachmentBinding row = ItemPendingAttachmentBinding.inflate(
                    inflater, container, false);
            String attachmentLabel = item.getDisplayName() != null
                    ? item.getDisplayName()
                    : item.getType();
            String mime = item.getMimeType();
            boolean isVisual = MessageDto.TYPE_IMAGE.equals(item.getType())
                    || MessageDto.TYPE_VIDEO.equals(item.getType())
                    || (mime != null && (mime.startsWith("image/") || mime.startsWith("video/")));
            if (isVisual) {
                row.pendingThumb.setImageTintList(null);
                Glide.with(owner).load(item.getUri()).centerCrop().into(row.pendingThumb);
            } else {
                int icon = MessageDto.TYPE_AUDIO.equals(item.getType())
                        ? R.drawable.ic_mic : R.drawable.ic_description;
                row.pendingThumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
                row.pendingThumb.setImageTintList(android.content.res.ColorStateList.valueOf(
                        com.google.android.material.color.MaterialColors.getColor(
                                row.pendingThumb, com.google.android.material.R.attr.colorOnSurfaceVariant)));
                row.pendingThumb.setImageResource(icon);
            }
            if (item.getState() == PendingAttachment.PendingState.FAILED) {
                int reasonRes = item.getError() != null
                        ? ChatErrorIds.messageId(item.getError())
                        : R.string.error_generic;
                row.pendingName.setText(context.getString(R.string.a11y_attachment_pending_failed,
                        attachmentLabel, context.getString(reasonRes)));
                row.pendingProgress.setVisibility(View.GONE);
                row.pendingPercent.setVisibility(View.GONE);
            } else {
                row.pendingName.setText(attachmentLabel);
                int pct = Math.max(0, Math.min(100, Math.round(item.getProgress() * 100f)));
                row.pendingProgress.setVisibility(View.VISIBLE);
                if (pct > 0) {
                    row.pendingProgress.setIndeterminate(false);
                    row.pendingProgress.setProgressCompat(pct, true);
                    row.pendingPercent.setText(context.getString(R.string.attachment_upload_progress_pct, pct));
                    row.pendingPercent.setVisibility(View.VISIBLE);
                } else {
                    row.pendingProgress.setIndeterminate(true);
                    row.pendingPercent.setVisibility(View.GONE);
                }
            }
            boolean canRetry = ChatViewModel.canRetryPendingAttachment(item);
            row.pendingRetry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
            row.pendingRetry.setOnClickListener(v -> retry.accept(item.getLocalId()));
            row.pendingRemove.setOnClickListener(v -> remove.accept(item.getLocalId()));
            container.addView(row.getRoot());
        }
        container.setVisibility(View.VISIBLE);
    }
}
