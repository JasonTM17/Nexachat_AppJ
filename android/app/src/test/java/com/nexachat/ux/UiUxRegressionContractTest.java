package com.nexachat.ux;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Regression contracts for the confirmed UI/UX defects fixed in the 1.2.98 wave. */
public final class UiUxRegressionContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void voiceRecordingCancelHintUsesRemainingFlexibleWidth() throws Exception {
        Document doc = parseRes("layout/include_chat_composer_bar.xml");
        Element label = findById(doc, "recordingCancelLabel");
        assertEquals("0dp", attr(label, ANDROID, "layout_width"));
        assertEquals("1", attr(label, ANDROID, "layout_weight"));
        assertEquals("end", attr(label, ANDROID, "gravity"));
    }

    @Test
    public void bottomDockSelectedStateUsesDistinctHighContrastTintAndPill() throws Exception {
        Document icons = parseRes("color/nexa_nav_icon_tint.xml");
        Element checkedIcon = firstWithAttr(icons, ANDROID, "state_checked", "true");
        assertNotNull("checked icon state missing", checkedIcon);
        assertEquals("?attr/colorOnPrimaryContainer", attr(checkedIcon, ANDROID, "color"));
        Element checkedPill = firstWithAttr(
                parseRes("color/dock_tab_surface.xml"), ANDROID, "state_checked", "true");
        assertNotNull("checked pill state missing", checkedPill);
        assertEquals("?attr/colorPrimaryContainer", attr(checkedPill, ANDROID, "color"));
    }

    @Test
    public void inboxTitleStopsBeforeTimestampAndBadges() throws Exception {
        Document doc = parseRes("layout/item_inbox_conversation.xml");
        Element title = findById(doc, "title");
        assertEquals("@id/titleEndBarrier", attr(title, APP, "layout_constraintEnd_toStartOf"));
        Element barrier = findById(doc, "titleEndBarrier");
        assertEquals("androidx.constraintlayout.widget.Barrier", barrier.getTagName());
        assertEquals("start", attr(barrier, APP, "barrierDirection"));
        assertEquals("time,trailingBadges", attr(barrier, APP, "constraint_referenced_ids"));
    }

    @Test
    public void shortsReactionAndCommentCountsAreTouchSized() throws Exception {
        Document dimens = parseRes("values/dimens_nexachat.xml");
        Element countHeight = findById(dimens, "short_video_count_min_height");
        assertEquals("@dimen/min_touch_target", countHeight.getTextContent().trim());
        Document layout = parseRes("layout/fragment_short_video.xml");
        for (String id : new String[] {"clipReactionCount", "clipCommentCount"}) {
            assertEquals("@dimen/short_video_count_min_height",
                    attr(findById(layout, id), ANDROID, "minHeight"));
        }
    }

    @Test
    public void groupInfoUsesOnCopyAndCreateGroupEmptyStateOffersFindPeople() throws Exception {
        String detail = read("java/com/nexachat/feature/group/ui/GroupDetailFragment.java");
        assertTrue(detail.contains("R.string.group_info_on"));
        assertFalse(detail.contains("R.string.inbox_filter_all"));
        String create = read("java/com/nexachat/feature/group/ui/CreateGroupFragment.java");
        assertTrue(create.contains("binding.emptyState.setAction(R.string.search_title"));
        assertTrue(create.contains("R.id.searchFragment"));
        String en = readRes("values/strings.xml");
        String vi = readRes("values-vi/strings.xml");
        assertTrue(en.contains("name=\"group_info_on\">On<"));
        assertTrue(vi.contains("name=\"group_info_on\">Bật<"));
    }

    @Test
    public void activeNowViewAllMatchesContactsDestinationAndClearsStaleAvatar() throws Exception {
        Document inbox = parseRes("layout/fragment_inbox.xml");
        assertEquals("@string/contacts_title",
                attr(findById(inbox, "activeNowViewAll"), ANDROID, "text"));
        String binder = read("java/com/nexachat/feature/inbox/ui/ActiveNowStripBinder.java");
        int elseStart = binder.indexOf("} else {\n            yourAvatar.setName(InboxIdentityRules.ownAvatarName(null));");
        assertTrue(elseStart > 0);
        assertTrue(binder.substring(elseStart, elseStart + 250).contains("setAvatarUrl(null)"));
    }

    @Test
    public void javaSourcesUseLocalizedCancelAndOkStringResources() throws Exception {
        List<String> offenders = new ArrayList<>();
        for (Path file : javaSources()) {
            if (Files.readString(file, StandardCharsets.UTF_8).contains("android.R.string.")) {
                offenders.add(file.getFileName().toString());
            }
        }
        assertTrue("framework strings used: " + offenders, offenders.isEmpty());
        assertTrue(readRes("values/strings.xml").contains("name=\"action_ok\">OK<"));
        String vi = readRes("values-vi/strings.xml");
        assertTrue(vi.contains("name=\"action_ok\">"));
        assertFalse(vi.contains("name=\"action_ok\">OK<"));
    }

    @Test
    public void groupCallActivityWrapsAppLocale() throws Exception {
        String source = read("java/com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        assertTrue(source.contains("attachBaseContext(Context newBase)"));
        assertTrue(source.contains("AppLocaleManager.wrapContext(newBase)"));
    }

    @Test
    public void feedSkeletonAndContactPickersExposeAccessibleState() throws Exception {
        Element skeleton = findById(parseRes("layout/view_loading_state.xml"),
                "loadingSkeletonContainer");
        assertEquals("@string/loading_status", attr(skeleton, ANDROID, "contentDescription"));
        assertEquals("polite", attr(skeleton, ANDROID, "accessibilityLiveRegion"));
        String picker = read("java/com/nexachat/feature/group/model/GroupContactPickerSupport.java");
        assertTrue(picker.contains("ViewCompat.setAccessibilityDelegate(row"));
        assertFalse(picker.contains("findViewById(R.id.rowContent)"));
    }

    @Test
    public void profileSaveErrorsRenderInlineAndEditSheetUsesSharedScaffold() throws Exception {
        String profile = read("java/com/nexachat/feature/profile/ui/ProfileFragment.java");
        assertTrue(profile.contains("binding.nameLayout.setError(state.isEditingName() ? saveErrorText : null)"));
        assertTrue(profile.contains("binding.bioLayout.setError(editingBio ? saveErrorText : null)"));
        assertTrue(profile.contains("ApiError error = state.getPasswordError();"));
        String sheet = read("java/com/nexachat/feature/profile/ui/ProfileEditSheet.java");
        assertTrue(sheet.contains("extends NexaBottomSheetFragment"));
        int insetsAt = sheet.indexOf("applySheetInsets(view)");
        assertTrue(insetsAt >= 0);
        assertEquals(insetsAt, sheet.lastIndexOf("applySheetInsets(view)"));
    }

    @Test
    public void appUpdateDialogIsScrollableAndFittedToTheWindow() throws Exception {
        String host = read("java/com/nexachat/feature/update/ui/AppUpdateDialogHost.java");
        assertTrue(host.contains("FormDialogs.scrollableBody(root)"));
        assertTrue(host.contains("FormDialogs.fitScrollableContent(dialog, scrollable)"));
    }

    @Test
    public void postAndShortsCommentSendReflectBlankAndSendingState() throws Exception {
        String detail = read("java/com/nexachat/feature/feed/ui/PostDetailFragment.java");
        assertTrue(detail.contains("binding.detailInput.addTextChangedListener"));
        assertTrue(detail.contains("FeedRules.canSubmitComment(composerText())"));
        assertTrue(detail.contains("binding.detailSend.setAlpha(enabled ? 1f : 0.38f)"));
        String sheet = read("java/com/nexachat/feature/feed/ui/ShortVideoCommentsSheet.java");
        assertTrue(sheet.contains("binding.commentsSend.setAlpha(enabled ? 1f : 0.38f)"));
    }

    @Test
    public void activityRowsAndChatHeaderComposeFullAccessibleLabels() throws Exception {
        String adapter = read("java/com/nexachat/feature/activity/adapter/ActivityAdapter.java");
        assertTrue(adapter.contains("holder.itemView.setContentDescription(description)"));
        assertTrue(adapter.contains("static String rowDescription("));
        String chat = read("java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(chat.contains("ChatToolbarPolicy.headerDescription("));
        assertTrue(chat.contains("binding.chatToolbar.setContentDescription(description)"));
        String policy = read("java/com/nexachat/feature/chat/model/ChatToolbarPolicy.java");
        assertTrue(policy.contains("static String headerDescription("));
    }

    @Test
    public void longFailureMetaWrapsAndEllipsizesInsideTheBubble() throws Exception {
        Document meta = parseRes("layout/include_message_bubble_meta.xml");
        Element status = findById(meta, "deliveryStatusText");
        assertEquals("end", attr(status, ANDROID, "ellipsize"));
        assertEquals("3", attr(status, ANDROID, "maxLines"));
        assertEquals("@dimen/bubble_meta_status_max_width", attr(status, ANDROID, "maxWidth"));
        Document dimens = parseRes("values/dimens_nexachat.xml");
        assertEquals("184dp", findById(dimens, "bubble_meta_status_max_width")
                .getTextContent().trim());
    }

    @Test
    public void groupAddMemberSheetRendersInlineLoadingAndErrorInsteadOfHiddenSnackbar() throws Exception {
        Document sheet = parseRes("layout/bottom_sheet_group_add_member.xml");
        findById(sheet, "addMemberLoading");
        Element error = findById(sheet, "addMemberError");
        assertEquals("polite", attr(error, ANDROID, "accessibilityLiveRegion"));
        String fragment = read("java/com/nexachat/feature/group/ui/AddMemberSheetFragment.java");
        assertTrue(fragment.contains("binding.addMemberLoading.setVisibility"));
        assertTrue(fragment.contains("binding.addMemberError.setText(GroupErrorText.resource(error))"));
        String host = read("java/com/nexachat/feature/group/ui/GroupDetailFragment.java");
        assertTrue(host.contains("!showLoadError && !state.isShowAddPicker()"));
    }

    @Test
    public void cameraPersistsModeLensFilterAndOffersSettingsWhenPermissionIsBlocked() throws Exception {
        Document layout = parseRes("layout/fragment_camera_capture.xml");
        findById(layout, "cameraPermissionPanel");
        assertEquals("@string/action_open_app_settings",
                attr(findById(layout, "cameraPermissionSettings"), ANDROID, "text"));
        assertEquals("@string/action_allow",
                attr(findById(layout, "cameraPermissionGrant"), ANDROID, "text"));
        String source = read("java/com/nexachat/feature/camera/ui/CameraCaptureFragment.java");
        assertTrue(source.contains("STATE_LENS_FACING"));
        assertTrue(source.contains("STATE_VIDEO_MODE"));
        assertTrue(source.contains("STATE_FILTER_PRESET"));
        assertTrue(source.contains("onSaveInstanceState(@NonNull Bundle outState)"));
        assertTrue(source.contains("shouldShowRequestPermissionRationale("));
        assertTrue(source.contains("ACTION_APPLICATION_DETAILS_SETTINGS"));
        assertTrue(source.contains("audioPermissionLauncher"));
        assertTrue(source.contains("permissionLauncher.launch(new String[] {Manifest.permission.CAMERA})"));
        assertTrue(source.contains("setSelected(!videoMode)"));
        assertTrue(source.contains("setStateDescription(binding.cameraModePhoto"));
    }

    @Test
    public void copyAndShareButtonsStackFullWidthSoNeitherLabelTruncates() throws Exception {
        Document sheet = parseRes("layout/sheet_qr_friend.xml");
        Element copy = findById(sheet, "copyQrLinkButton");
        Element share = findById(sheet, "shareQrLinkButton");
        assertEquals("match_parent", attr(copy, ANDROID, "layout_width"));
        assertEquals("match_parent", attr(share, ANDROID, "layout_width"));
        Element copyRow = (Element) copy.getParentNode();
        assertEquals("vertical", attr(copyRow, ANDROID, "orientation"));
    }

    @Test
    public void friendRequestDialogOffersBinaryAcceptDeclineWithoutDuplicateCancel() throws Exception {
        String activity = read("java/com/nexachat/feature/activity/ui/ActivityFragment.java");
        assertTrue(activity.contains("setPositiveButton(R.string.activity_friend_accept"));
        assertTrue(activity.contains("setNegativeButton(R.string.activity_friend_decline"));
        assertFalse(activity.contains("setNeutralButton(R.string.action_cancel, null)"));
    }

    @Test
    public void addContactDialogUsesFixedDialogActionAndInlineFormatValidation() throws Exception {
        String contacts = read("java/com/nexachat/feature/contacts/ui/ContactsFragment.java");
        assertTrue(contacts.contains(".setPositiveButton(R.string.action_search, null)"));
        assertTrue(contacts.contains("addActionButton = addDialog.getButton"));
        assertFalse(contacts.contains("root.addView(addActionButton"));
        assertTrue(contacts.contains("dialogScroll.fullScroll(View.FOCUS_DOWN)"));
        String errorIds = read("java/com/nexachat/feature/contacts/model/ContactErrorIds.java");
        assertTrue(errorIds.contains("INVALID_CONTACT_INPUT"));
        assertTrue(errorIds.contains("R.string.add_contact_invalid_input"));
        String detector = read("java/com/nexachat/feature/contacts/model/AddContactInputDetector.java");
        assertTrue(detector.contains("looksLikePhone"));
    }

    @Test
    public void videoCallYieldsToReadableTitleAndStaysReachableInOverflow() throws Exception {
        // UX-01: video is the first action demoted after the title budget; the overflow
        // menu always exposes VIDEO_CALL when the policy moves it off the bar.
        assertTrue(com.nexachat.feature.chat.model.ChatToolbarPolicy.videoCallInOverflow(411, 1f));
        assertTrue(com.nexachat.feature.chat.model.ChatToolbarPolicy.videoCallInOverflow(360, 1f));
        assertFalse(com.nexachat.feature.chat.model.ChatToolbarPolicy.videoCallInOverflow(480, 1f));
        assertTrue(com.nexachat.feature.chat.model.ChatToolbarPolicy.videoCallToolbarAvailable(480, 1f));
        String menu = read("java/com/nexachat/feature/chat/model/ChatMenuPolicy.java");
        assertTrue(menu.contains("if (videoInOverflow) {")
                && menu.contains("new Item(R.string.cd_video_call, Action.VIDEO_CALL)"));
    }

    @Test
    public void inboxProfileShortcutUsesHostDockAndNavFallback() throws Exception {
        String inbox = read("java/com/nexachat/feature/inbox/ui/InboxFragment.java");
        assertTrue(inbox.contains("private void openProfileTab()"));
        assertTrue(inbox.contains("host.selectBottomNavDestination(R.id.profileFragment)"));
        assertTrue(inbox.contains("BottomNavPolicy.buildTabSwitchNavOptions()"));
        String host = read("java/com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue(host.contains("public boolean selectBottomNavDestination("));
        assertTrue(host.contains("bottomNav.setSelectedItemId(destinationId)"));
    }

    @Test
    public void initialSyncReplayDoesNotDoubleCountInboxUnread() throws Exception {
        String store = read("java/com/nexachat/data/sync/SyncPageStore.java");
        assertTrue(store.contains("long unreadThroughSeq"));
        assertTrue(store.contains("committed.getSeq() > unreadThroughSeq"));
    }

    @Test
    public void activityRowDescriptionIncludesUnreadStateOnlyWhenUnread() throws Exception {
        // Covered by package-local ActivityAdapterDescriptionTest; kept here as a pointer test.
        assertTrue(read("java/com/nexachat/feature/activity/adapter/ActivityAdapter.java")
                .contains("rowDescription("));
    }

    private static List<Path> javaSources() throws Exception {
        List<Path> sources = new ArrayList<>();
        for (Path root : new Path[] {
                Path.of("src/main/java"), Path.of("app/src/main/java"),
                Path.of("android/app/src/main/java")}) {
            if (Files.isDirectory(root)) {
                try (var stream = Files.walk(root)) {
                    stream.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
                }
                return sources;
            }
        }
        throw new IllegalStateException("Missing Java source root");
    }

    private static String read(String relative) throws Exception {
        for (Path root : new Path[] {
                Path.of("src/main"), Path.of("app/src/main"), Path.of("android/app/src/main")}) {
            Path candidate = root.resolve(relative);
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing source " + relative);
    }

    private static String readRes(String relative) throws Exception {
        for (Path root : new Path[] {
                Path.of("src/main/res"), Path.of("app/src/main/res"),
                Path.of("android/app/src/main/res")}) {
            Path candidate = root.resolve(relative);
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing resource " + relative);
    }

    private static Document parseRes(String relative) throws Exception {
        File file = null;
        for (Path root : new Path[] {
                Path.of("src/main/res"), Path.of("app/src/main/res"),
                Path.of("android/app/src/main/res")}) {
            Path candidate = root.resolve(relative);
            if (Files.isRegularFile(candidate)) {
                file = candidate.toFile();
                break;
            }
        }
        assertNotNull("Missing resource " + relative, file);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String value = attr(element, ANDROID, "id");
            if (("@+id/" + id).equals(value) || ("@id/" + id).equals(value)) {
                return element;
            }
            if (element.getTagName().equals("dimen") || element.getTagName().equals("string")
                    || element.getTagName().equals("color")) {
                if (id.equals(element.getAttribute("name"))) {
                    return element;
                }
            }
        }
        assertNotNull("Missing id/name " + id, null);
        return null;
    }

    private static Element firstWithAttr(Document doc, String ns, String name, String value) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (value.equals(attr(element, ns, name))) {
                return element;
            }
        }
        return null;
    }

    private static String attr(Element element, String namespace, String name) {
        return element.getAttributeNS(namespace, name);
    }
}
