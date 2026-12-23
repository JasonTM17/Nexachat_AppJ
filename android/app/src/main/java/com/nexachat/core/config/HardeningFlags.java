package com.nexachat.core.config;

import androidx.annotation.VisibleForTesting;

/**
 * Runtime/compile toggles for Phase 1 production-hardening behavioral fixes so
 * individual changes can be tested or rolled back without structural rewrites.
 */
public final class HardeningFlags {

    private static volatile boolean expeditedPush = true;
    private static volatile boolean messagesChannelV2 = true;
    private static volatile boolean cacheFirstAttachmentDownload = true;
    private static volatile boolean bubblesEnabled = true;
    private static volatile boolean presignedVideoUpload = true;

    private HardeningFlags() {
    }

    public static boolean expeditedPushEnabled() {
        return expeditedPush;
    }

    public static boolean messagesChannelV2Enabled() {
        return messagesChannelV2;
    }

    public static boolean cacheFirstAttachmentDownloadEnabled() {
        return cacheFirstAttachmentDownload;
    }

    public static boolean bubblesEnabled() {
        return bubblesEnabled;
    }

    public static boolean presignedVideoUploadEnabled() {
        return presignedVideoUpload;
    }

    @VisibleForTesting
    public static void setExpeditedPushForTest(boolean enabled) {
        expeditedPush = enabled;
    }

    @VisibleForTesting
    public static void setMessagesChannelV2ForTest(boolean enabled) {
        messagesChannelV2 = enabled;
    }

    @VisibleForTesting
    public static void setCacheFirstAttachmentDownloadForTest(boolean enabled) {
        cacheFirstAttachmentDownload = enabled;
    }

    @VisibleForTesting
    public static void setBubblesForTest(boolean enabled) {
        bubblesEnabled = enabled;
    }

    @VisibleForTesting
    public static void setPresignedVideoUploadForTest(boolean enabled) {
        presignedVideoUpload = enabled;
    }

    @VisibleForTesting
    public static void resetForTest() {
        expeditedPush = true;
        messagesChannelV2 = true;
        cacheFirstAttachmentDownload = true;
        bubblesEnabled = true;
        presignedVideoUpload = true;
    }
}
