package com.nexachat.feature.media.model;

import android.os.Parcel;
import android.os.Parcelable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Objects;
/** One attachment item shown as a page in {@link MediaViewerFragment}. */
public final class MediaViewerItem implements Parcelable {

    @NonNull private final String attachmentId;
    @Nullable private final String displayName;
    @Nullable private final String mimeType;
    @Nullable private final String senderName;
    private final long sentAtEpochMs;

    public MediaViewerItem(
            @NonNull String attachmentId,
            @Nullable String displayName,
            @Nullable String mimeType,
            @Nullable String senderName,
            long sentAtEpochMs) {
        this.attachmentId = Objects.requireNonNull(attachmentId, "attachmentId");
        this.displayName = displayName;
        this.mimeType = mimeType;
        this.senderName = senderName;
        this.sentAtEpochMs = sentAtEpochMs;
    }

    private MediaViewerItem(Parcel in) {
        this.attachmentId = Objects.requireNonNullElse(in.readString(), "");
        this.displayName = in.readString();
        this.mimeType = in.readString();
        this.senderName = in.readString();
        this.sentAtEpochMs = in.readLong();
    }

    @NonNull public String getAttachmentId() { return attachmentId; }
    @Nullable public String getDisplayName() { return displayName; }
    @Nullable public String getMimeType() { return mimeType; }
    @Nullable public String getSenderName() { return senderName; }
    public long getSentAtEpochMs() { return sentAtEpochMs; }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(@NonNull Parcel dest, int flags) {
        dest.writeString(attachmentId);
        dest.writeString(displayName);
        dest.writeString(mimeType);
        dest.writeString(senderName);
        dest.writeLong(sentAtEpochMs);
    }

    public static final Creator<MediaViewerItem> CREATOR = new Creator<>() {
        @Override
        public MediaViewerItem createFromParcel(Parcel in) {
            return new MediaViewerItem(in);
        }

        @Override
        public MediaViewerItem[] newArray(int size) {
            return new MediaViewerItem[size];
        }
    };

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof MediaViewerItem that)) {
            return false;
        }
        return sentAtEpochMs == that.sentAtEpochMs
                && attachmentId.equals(that.attachmentId)
                && Objects.equals(displayName, that.displayName)
                && Objects.equals(mimeType, that.mimeType)
                && Objects.equals(senderName, that.senderName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(attachmentId, displayName, mimeType, senderName, sentAtEpochMs);
    }
}
