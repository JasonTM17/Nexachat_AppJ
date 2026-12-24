package com.nexachat.core.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Contract guards for the mobile UI/UX deep remediation (UX-01..UX-19). */
public final class UiUxDeepFixContractTest {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    @Test
    public void hostActivityIncludesDisplayCutoutInsets() throws Exception {
        String source = read("src/main/java/com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue(source.contains("WindowInsetsCompat.Type.displayCutout()"));
    }

    @Test
    public void chatOpenPeerProfileGuardsStateSavedAndDuplicateTag() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        int start = source.indexOf("private void openPeerProfile()");
        int end = source.indexOf("private void openGroupInfo()", start);
        assertTrue(start >= 0 && end > start);
        String body = source.substring(start, end);
        assertTrue(body.contains("getParentFragmentManager().isStateSaved()"));
        assertTrue(body.contains("findFragmentByTag("));
    }

    @Test
    public void profileEditSheetUsesSharedScaffoldAndBlankBioCheck() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/profile/ui/ProfileEditSheet.java");
        assertTrue(source.contains("extends NexaBottomSheetFragment"));
        assertTrue(source.contains("applySheetInsets(view)"));
        assertTrue(source.contains("bio == null || bio.isBlank()"));
        assertFalse(source.contains("dismiss();"));
    }

    @Test
    public void groupCallActivityConfirmsBackPressWhenRoomOpened() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        assertTrue(source.contains("OnBackPressedCallback"));
        assertTrue(source.contains("R.string.group_call_leave_confirm_title"));
        assertTrue(source.contains("leaveConfirmDialog.dismiss()"));
    }

    @Test
    public void callLayoutsUseEdgeToEdgeInsetsWithoutFitsSystemWindows() throws Exception {
        for (String layout : new String[] {
                "src/main/res/layout/activity_call.xml",
                "src/main/res/layout-land/activity_call.xml",
                "src/main/res/layout/activity_incoming_call.xml"
        }) {
            String xml = read(layout);
            assertFalse(layout + " should not rely on fitsSystemWindows",
                    xml.contains("android:fitsSystemWindows=\"true\""));
        }
        String call = read("src/main/java/com/nexachat/call/ui/CallActivity.java");
        assertTrue(call.contains("setDecorFitsSystemWindows(getWindow(), false)"));
        assertTrue(call.contains("WindowInsetsCompat.Type.displayCutout()"));
        assertTrue(call.contains("headerStart + (rtl ? safe.right : safe.left)"));
        assertTrue(call.contains("headerEnd + (rtl ? safe.left : safe.right)"));
        assertTrue(call.contains("rtl ? safe.left : safe.right"));
        String incoming = read("src/main/java/com/nexachat/call/ui/IncomingCallActivity.java");
        assertTrue(incoming.contains("setDecorFitsSystemWindows(getWindow(), false)"));
        assertTrue(incoming.contains("WindowInsetsCompat.Type.displayCutout()"));
        for (String style : new String[] {
                "src/main/res/values/styles_call.xml",
                "src/main/res/values-night/styles_call.xml"
        }) {
            String xml = read(style);
            assertTrue(style + " should opt into shortEdges cutout mode for API 28-34",
                    xml.contains("windowLayoutInDisplayCutoutMode")
                            && xml.contains(">shortEdges<"));
        }
    }

    @Test
    public void scrollableSheetsDialogsAndCallDockAreProtected() throws Exception {
        String qr = read("src/main/res/layout/sheet_qr_friend.xml");
        assertTrue(qr.contains("NestedScrollView"));
        assertTrue(qr.contains("@dimen/qr_image_size"));
        assertTrue(qr.contains("@dimen/qr_preview_height"));

        String update = read("src/main/res/layout/dialog_app_update.xml");
        assertTrue(update.contains("NestedScrollView"));
        assertTrue(update.contains("layout_constrainedHeight=\"true\""));
        assertTrue(update.contains("androidx.constraintlayout.helper.widget.Flow"));

        String host = read("src/main/res/layout/activity_nexa_host.xml");
        assertTrue(host.contains("@layout/view_update_banner"));
        String banner = read("src/main/res/layout/view_update_banner.xml");
        assertTrue(banner.contains("updateBannerLater,updateBannerAction"));

        String lang = read("src/main/res/layout/dialog_language_picker.xml");
        assertFalse(lang.contains("android:maxHeight="));
        assertTrue(lang.contains("layout_constraintHeight_max=\"320dp\""));

        String picker = read("src/main/res/layout/dialog_location_picker.xml");
        assertTrue(picker.contains("android:minHeight=\"96dp\""));
        assertTrue(picker.contains("<ScrollView"));
        assertTrue(picker.contains("androidx.constraintlayout.helper.widget.Flow"));
        String pickerLand = read("src/main/res/layout-land/dialog_location_picker.xml");
        assertTrue(pickerLand.contains("android:minHeight=\"64dp\""));
        assertTrue(pickerLand.contains("<ScrollView"));
        assertTrue(pickerLand.contains("androidx.constraintlayout.helper.widget.Flow"));
        String pickerJava = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationPickerDialog.java");
        int rrStart = pickerJava.indexOf("private void renderResults(");
        int rrEnd = pickerJava.indexOf("private void renderNoResults()", rrStart);
        assertTrue(rrStart >= 0 && rrEnd > rrStart);
        assertTrue(pickerJava.substring(rrStart, rrEnd)
                .contains("binding.pickerResults.setVisibility(View.VISIBLE);"));

        String callControls = read("src/main/res/layout/view_call_controls.xml");
        assertTrue(callControls.contains("<HorizontalScrollView"));
    }

    @Test
    public void accessibilityMotionAndApi35GuardsAreApplied() throws Exception {
        Document ask = parse("src/main/res/layout/bottom_sheet_ask_chat.xml");
        Element live = findById(ask, "askLiveAnnouncement");
        assertNotNull(live);
        assertFalse("1sp".equals(live.getAttributeNS(ANDROID_NS, "textSize")));

        String askJava = read("src/main/java/com/nexachat/feature/ask/ui/AskBottomSheetFragment.java");
        assertTrue(askJava.contains("ValueAnimator.areAnimatorsEnabled()"));
        String postAdapter = read("src/main/java/com/nexachat/feature/feed/adapter/PostAdapter.java");
        assertTrue(postAdapter.contains("ValueAnimator.areAnimatorsEnabled()"));

        for (String feedXml : new String[] {
                "src/main/res/layout/fragment_public_feed.xml",
                "src/main/res/layout-land/fragment_public_feed.xml"
        }) {
            Element chip = findById(parse(feedXml), "feedAuthorFilterChip");
            assertNotNull(chip);
            assertEquals("@dimen/min_touch_target",
                    chip.getAttributeNS(ANDROID_NS, "minHeight"));
        }

        String viewer = read("src/main/java/com/nexachat/feature/feed/ui/ProfilePhotoViewerDialogFragment.java");
        assertTrue(viewer.contains("Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM"));
    }

    @Test
    public void visualPolishAndSnackbarConsistencyAreWired() throws Exception {
        Document detailDoc = parse("src/main/res/layout/fragment_group_detail.xml");
        assertNotNull(findById(detailDoc, "quickActionsRow1"));
        assertNotNull(findById(detailDoc, "quickActionsRow2"));
        assertNotNull(findById(detailDoc, "memberSearchBar"));
        assertNotNull(findById(detailDoc, "memberSearchClear"));

        String feed = read("src/main/java/com/nexachat/feature/feed/ui/PublicFeedFragment.java");
        assertTrue(feed.contains("binding.feedCompose.hide()"));
        assertTrue(feed.contains("binding.feedCompose.show()"));
        assertTrue(feed.contains("if (binding.feedCompose.isShown())"));
        assertTrue(feed.contains("!binding.feedList.canScrollVertically(-1)"));

        String groupDetail = read("src/main/java/com/nexachat/feature/group/ui/GroupDetailFragment.java");
        int filterStart = groupDetail.indexOf("private void filterMembers(");
        int filterEnd = groupDetail.indexOf("private void render(", filterStart);
        assertTrue(filterStart >= 0 && filterEnd > filterStart);
        assertTrue(groupDetail.substring(filterStart, filterEnd)
                .contains("binding.memberSearchClear.setVisibility("));

        String activity = read("src/main/java/com/nexachat/feature/activity/ui/ActivityFragment.java");
        assertTrue(activity.contains("Snackbar.make("));
        assertFalse(activity.contains("Toast.makeText"));

        String report = read("src/main/java/com/nexachat/feature/safety/ui/ReportSheetFragment.java");
        assertTrue(report.contains("RESULT_NOTE_REPORTED"));
        assertFalse(report.contains("Toast.makeText"));

        String rail = read("src/main/java/com/nexachat/feature/notes/ui/NotesRail.java");
        assertTrue(rail.contains("ReportSheetFragment.RESULT_NOTE_REPORTED"));
    }

    private static String read(String relative) throws Exception {
        Path[] candidates = {
            Path.of(relative),
            Path.of("app/" + relative),
            Path.of("android/app/" + relative)
        };
        for (Path path : candidates) {
            if (Files.isRegularFile(path)) {
                return Files.readString(path, StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing file: " + relative);
    }

    private static Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder()
                .parse(new java.io.ByteArrayInputStream(read(relative).getBytes(StandardCharsets.UTF_8)));
    }

    private static Element findById(Document doc, String id) {
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            if (("@+id/" + id).equals(el.getAttributeNS(ANDROID_NS, "id"))) {
                return el;
            }
        }
        return null;
    }
}
