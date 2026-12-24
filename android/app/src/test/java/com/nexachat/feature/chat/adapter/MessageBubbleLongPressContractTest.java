package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/**
 * Locks the sweep fix for unreachable message actions: a clickable media, file,
 * link-preview or location child consumes the touch stream, so each one must
 * forward a long press to the same action sheet the row opens, without
 * disturbing its ordinary tap behaviour.
 */
public final class MessageBubbleLongPressContractTest {

    private static final String BINDER =
            "feature/chat/adapter/MessageBubbleBinder.java";

    private static final String PREVIEW =
            "feature/chat/adapter/MessageLinkPreviewBinder.java";

    @Test
    public void clickableBubbleChildrenForwardTheLongPress() throws Exception {
        String source = readSource(BINDER);
        assertTrue("one shared forwarder keeps every child on the row contract",
                source.contains("private void forwardMessageLongPress("));
        assertTrue(source.contains("actionListener.onMessageLongPress(message.getId())"));
        assertTrue("single-photo bubbles", source.contains("forwardMessageLongPress(image, message)"));
        assertTrue("video/audio play control", source.contains("forwardMessageLongPress(play, message)"));
        assertTrue("file tile", source.contains("forwardMessageLongPress(fileName, message)"));
        assertTrue("album cells", source.contains("forwardMessageLongPress(cell, message)"));
        assertTrue("link-preview card uses the same long-press handler",
                source.contains("new MessageLinkPreviewBinder(this::sharedCardPalette, this::forwardMessageLongPress)"));
        assertTrue(source.contains("linkPreviews.bind(root, message)"));
        assertTrue("link-preview card", readSource(PREVIEW).contains("forwardLongPress.accept(card, message)"));
    }

    @Test
    public void longPressConsumesTheGestureSoTheSheetNeverFiresTwice() throws Exception {
        String source = readSource(BINDER);
        int forwarder = source.indexOf("target.setOnLongClickListener(v -> {");
        assertTrue("children must own the long press", forwarder >= 0);
        String body = source.substring(forwarder, source.indexOf("});", forwarder));
        assertTrue("the child long press returns true, so no click follows",
                body.contains("onMessageLongPress(message.getId())")
                        && body.contains("return true;"));
        assertFalse("media children must not call onMessageTap from the long-press path",
                body.contains("onMessageTap("));
    }

    @Test
    public void normalTapsKeepTheirOwnBehaviours() throws Exception {
        String source = readSource(BINDER);
        assertTrue("photo tap still opens the viewer",
                source.contains("image.setOnClickListener(v -> openAttachment(message, attachment, true))"));
        assertTrue("file tap still opens the file",
                source.contains("openAttachment(message, attachment, false)"));
        assertTrue("link-preview tap still opens the browser",
                readSource(PREVIEW).contains("startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))"));
    }

    @Test
    public void recycledChildrenDropStaleLongPressHandlers() throws Exception {
        String source = readSource(BINDER);
        assertTrue("the album grid must clear long presses on rebind",
                source.contains("cell.setOnLongClickListener(null)"));
        assertTrue("the image slot must clear long presses on rebind",
                source.contains("image.setOnLongClickListener(null)"));
    }

    @Test
    public void everyClickableMessageChildForwardsLongPress() throws Exception {
        String source = readSource(BINDER);
        assertTrue("translation retry row",
                source.contains("forwardMessageLongPress(errorRow, message)"));
        assertTrue("reply quote",
                source.contains("forwardMessageLongPress(replyInclude, message)"));
        assertTrue("shared contact card",
                source.contains("forwardMessageLongPress(card, message)"));
        assertTrue("shared contact message button",
                source.contains("forwardMessageLongPress(messageButton, message)"));
        assertTrue("shared contact add button",
                source.contains("forwardMessageLongPress(addButton, message)"));
        assertTrue("reaction chip",
                source.contains("forwardMessageLongPress(view, message)"));
        assertTrue("voice rows use the shared voice wiring",
                source.contains("wireVoiceLongPress(root, message)"));
        for (String id : new String[]{
                "voicePlayerRoot", "voicePlayButton", "voiceSpeedButton", "voiceWaveform"}) {
            assertTrue("voice control long press: " + id,
                    source.contains("forwardMessageLongPress(root.findViewById(R.id."
                            + id + "), message)"));
        }
    }

    @Test
    public void tombstonesAndMissingListenersDoNotWireActions() throws Exception {
        String source = readSource(BINDER);
        int forwarder = source.indexOf("private void forwardMessageLongPress(");
        assertTrue(forwarder >= 0);
        String body = source.substring(forwarder, source.indexOf("target.setOnLongClickListener(v -> {", forwarder));
        assertTrue("no listener means no stale gesture handling",
                body.contains("actionListener == null"));
        assertTrue("deleted messages have no actions to offer",
                body.contains("MessageUiRules.isTombstone("));
    }

    @Test
    public void waveformRecognizesLongPressBeforeSeeking() throws Exception {
        String source = readSource("feature/chat/voice/ui/WaveformView.java");
        assertTrue("the waveform must invoke its long-click listener after a hold",
                source.contains("performLongClick()"));
        assertTrue("long press scheduling must be cancelled by drag or up/cancel",
                source.contains("postDelayed(longPressRunnable")
                        && source.contains("removeCallbacks(longPressRunnable)"));
        assertTrue("a completed long press must not also perform the seek click",
                source.contains("if (longPressTriggered)"));
    }

    private static String readSource(String relativePath) throws Exception {
        File[] candidates = new File[]{
                new File("src/main/java/com/nexachat/" + relativePath),
                new File("app/src/main/java/com/nexachat/" + relativePath),
                new File("android/app/src/main/java/com/nexachat/" + relativePath),
                new File("../app/src/main/java/com/nexachat/" + relativePath)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate source " + relativePath);
    }
}
