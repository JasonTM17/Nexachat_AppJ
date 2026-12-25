package com.nexachat.notification.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.app.PendingIntent;
import android.os.Build;
import com.nexachat.core.config.HardeningFlags;
import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.After;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
public final class MessageNotificationsPhase6Test {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    @After
    public void tearDown() {
        HardeningFlags.resetForTest();
    }

    @Test
    public void interactivePendingIntentFlagsRequireMutableOnApi31Plus() {
        int api31Flags = MessageNotifications.interactivePendingIntentFlags(Build.VERSION_CODES.S);
        assertTrue((api31Flags & PendingIntent.FLAG_MUTABLE) != 0);
        assertTrue((api31Flags & PendingIntent.FLAG_UPDATE_CURRENT) != 0);
        assertEquals(0, api31Flags & PendingIntent.FLAG_IMMUTABLE);

        int api30Flags = MessageNotifications.interactivePendingIntentFlags(Build.VERSION_CODES.R);
        assertEquals(PendingIntent.FLAG_UPDATE_CURRENT, api30Flags);
    }

    @Test
    public void staticContentPendingIntentFlagsRemainImmutable() {
        int flags = MessageNotifications.staticPendingIntentFlags(Build.VERSION_CODES.S);
        assertTrue((flags & PendingIntent.FLAG_IMMUTABLE) != 0);
        assertTrue((flags & PendingIntent.FLAG_UPDATE_CURRENT) != 0);
        assertEquals(0, flags & PendingIntent.FLAG_MUTABLE);
    }

    @Test
    public void bubbleAndQuickReplyPendingIntentsRequireMutableOnApi31Plus() {
        int bubbleFlags = MessageNotifications.bubblePendingIntentFlags(Build.VERSION_CODES.S);
        assertTrue((bubbleFlags & PendingIntent.FLAG_MUTABLE) != 0);
        assertTrue((bubbleFlags & PendingIntent.FLAG_UPDATE_CURRENT) != 0);
        assertEquals(0, bubbleFlags & PendingIntent.FLAG_IMMUTABLE);

        int api30BubbleFlags = MessageNotifications.bubblePendingIntentFlags(Build.VERSION_CODES.R);
        assertEquals(PendingIntent.FLAG_UPDATE_CURRENT, api30BubbleFlags);

        int quickReplyFlags = MessageNotifications.interactivePendingIntentFlags(
                Build.VERSION_CODES.S);
        assertTrue((quickReplyFlags & PendingIntent.FLAG_MUTABLE) != 0);
    }

    @Test
    public void bubblesEligibilityRequiresApi30PlusAndFeatureFlag() {
        assertFalse(MessageNotifications.isBubbleEligible(Build.VERSION_CODES.Q, true));
        assertTrue(MessageNotifications.isBubbleEligible(Build.VERSION_CODES.R, true));
        assertFalse(MessageNotifications.isBubbleEligible(Build.VERSION_CODES.VANILLA_ICE_CREAM, false));

        assertTrue(HardeningFlags.bubblesEnabled());
        HardeningFlags.setBubblesForTest(false);
        assertFalse(HardeningFlags.bubblesEnabled());
    }

    @Test
    public void quickReplyWatermarkKeepsNewerMessagesArrivedDuringReply() {
        assertEquals(11L, MessageNotifications.recentTurnsWatermark(10L, 11L, true));
        assertEquals(10L, MessageNotifications.recentTurnsWatermark(10L, 11L, false));
        assertEquals(10L, MessageNotifications.recentTurnsWatermark(10L, 9L, true));
        assertEquals(Long.MAX_VALUE,
                MessageNotifications.recentTurnsWatermark(0L, 11L, true));
    }

    @Test
    public void manifestRegistersBubbleActivityAndQuickReplyReceiverNonExported() throws Exception {
        File manifest = locateManifest();
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document doc = factory.newDocumentBuilder().parse(manifest);

        Element bubbleActivity = findByName(doc.getElementsByTagName("activity"), ".notification.ui.ChatBubbleActivity");
        assertTrue("ChatBubbleActivity must be declared in AndroidManifest", bubbleActivity != null);
        assertEquals("false", bubbleActivity.getAttributeNS(ANDROID_NS, "exported"));
        assertEquals("true", bubbleActivity.getAttributeNS(ANDROID_NS, "allowEmbedded"));
        assertEquals("true", bubbleActivity.getAttributeNS(ANDROID_NS, "resizeableActivity"));
        assertEquals("always", bubbleActivity.getAttributeNS(ANDROID_NS, "documentLaunchMode"));

        Element quickReplyReceiver = findByName(doc.getElementsByTagName("receiver"), ".notification.receiver.QuickReplyReceiver");
        assertTrue("QuickReplyReceiver must be declared in AndroidManifest", quickReplyReceiver != null);
        assertEquals("false", quickReplyReceiver.getAttributeNS(ANDROID_NS, "exported"));
    }

    private static Element findByName(NodeList list, String expectedName) {
        for (int i = 0; i < list.getLength(); i++) {
            Element el = (Element) list.item(i);
            if (expectedName.equals(el.getAttributeNS(ANDROID_NS, "name"))) {
                return el;
            }
        }
        return null;
    }

    private static File locateManifest() {
        File[] candidates = {
                new File("src/main/AndroidManifest.xml"),
                new File("app/src/main/AndroidManifest.xml"),
                new File("android/app/src/main/AndroidManifest.xml")
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("AndroidManifest.xml not found");
    }
}
