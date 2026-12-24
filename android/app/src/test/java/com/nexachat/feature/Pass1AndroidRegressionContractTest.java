package com.nexachat.feature;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.ui.support.PreviewText;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Contract guards for Pass-1 Android lifecycle, composer churn, and XML a11y fixes (R-3, R-4, R-6).
 */
public final class Pass1AndroidRegressionContractTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void callDialogsDetachDismissListenerBeforeTearDownAndSkipConfigChangeFinish() throws Exception {
        for (String rel : new String[]{
                "com/nexachat/call/ui/CallActivity.java",
                "com/nexachat/call/ui/IncomingCallActivity.java"}) {
            String src = read(rel);
            assertTrue(rel + " must clear dismiss listener before tearing down dialog",
                    src.contains("setOnDismissListener(null)"));
            assertTrue(rel + " must skip finish() when changing configurations",
                    src.contains("isChangingConfigurations()"));
        }
    }

    @Test
    public void summarySheetPreservesViewModelStateAcrossConfigChanges() throws Exception {
        String src = read("com/nexachat/feature/summary/ui/SummaryBottomSheetFragment.java");
        int start = src.indexOf("public void onDismiss(");
        assertTrue("onDismiss must exist", start >= 0);
        int end = src.indexOf("\n    @Override", start + 1);
        if (end < 0) {
            end = src.length();
        }
        String body = src.substring(start, end);
        assertTrue("SummaryBottomSheetFragment.onDismiss must guard viewModel.dismiss() on isChangingConfigurations",
                body.contains("isChangingConfigurations()") && body.contains("viewModel.dismiss()"));
    }

    @Test
    public void chatFragmentDedupesHeaderAvatarLoadsAndResetsKeyOnDestroyView() throws Exception {
        String src = read("com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue("lastHeaderAvatarKey field must track header avatar identity",
                src.contains("lastHeaderAvatarKey"));
        int destroyStart = src.indexOf("public void onDestroyView(");
        assertTrue("onDestroyView must exist", destroyStart >= 0);
        int destroyEnd = src.indexOf("super.onDestroyView()", destroyStart);
        assertTrue("super.onDestroyView must exist inside onDestroyView", destroyEnd > destroyStart);
        assertTrue("onDestroyView must clear lastHeaderAvatarKey",
                src.substring(destroyStart, destroyEnd).contains("lastHeaderAvatarKey = null"));
    }

    @Test
    public void previewBoundsAdaptWithoutTruncatingTheLayout() throws Exception {
        assertAdaptivePreview("layout/item_note_card.xml", "@+id/noteCardName", PreviewText.NOTE_NAME, 1, 3);
        assertAdaptivePreview("layout/sheet_schedule_send.xml", "@+id/scheduleSendBody", PreviewText.DRAFT, 3, 5);
        assertAdaptivePreview("layout/item_scheduled_message.xml", "@+id/scheduledBody", PreviewText.SCHEDULED, 2, 4);
        assertAdaptivePreview("layout/item_starred_message.xml", "@+id/starredSnippet", PreviewText.STARRED, 2, 4);
        assertTrue(read("com/nexachat/feature/notes/ui/NotesRail.java")
                .contains("PreviewText.NOTE_NAME.collapse(card.noteCardName)"));
        assertTrue(read("com/nexachat/feature/safety/adapter/StarredMessageAdapter.java")
                .contains("PreviewText.STARRED.collapse(holder.snippet)"));
        assertTrue(read("com/nexachat/feature/scheduled/adapter/ScheduledMessageAdapter.java")
                .contains("PreviewText.SCHEDULED.bindExpandable("));
        assertTrue(read("com/nexachat/feature/scheduled/ui/ScheduleSendSheet.java")
                .contains("PreviewText.DRAFT.bindExpandable("));
    }

    private static void assertAdaptivePreview(String layoutRel, String viewId,
                                              PreviewText preview, int normal, int large) throws Exception {
        assertEquals(normal, preview.lines(1f));
        assertEquals(large, preview.lines(1.3f));
        assertEquals(large, preview.lines(2f));
        Document doc = parse(res(layoutRel));
        NodeList all = doc.getElementsByTagName("*");
        boolean matched = false;
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            if (viewId.equals(el.getAttributeNS(NS_ANDROID, "id"))) {
                assertEquals("wrap_content", el.getAttributeNS(NS_ANDROID, "layout_height"));
                assertEquals("", el.getAttributeNS(NS_ANDROID, "ellipsize"));
                assertEquals("", el.getAttributeNS(NS_ANDROID, "maxLines"));
                matched = true;
            }
        }
        assertTrue(layoutRel + " must contain view " + viewId, matched);
    }

    private static File res(String relative) {
        for (File candidate : new File[]{
                new File("src/main/res", relative),
                new File("app/src/main/res", relative),
                new File("android/app/src/main/res", relative),
                new File("../app/src/main/res", relative)
        }) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Missing res " + relative);
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }

    private static Document parse(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }
}
