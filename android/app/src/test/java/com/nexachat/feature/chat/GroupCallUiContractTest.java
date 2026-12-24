package com.nexachat.feature.chat;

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
/** Layout, copy, and wiring contracts for the active group-call discovery banner and join media. */
public final class GroupCallUiContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void groupCallBannerExistsInBothOrientationsWithAccessibleActions() throws Exception {
        for (String dir : new String[]{"layout", "layout-land"}) {
            Document doc = parse(resDir().resolve(dir).resolve("fragment_chat.xml"));
            Element banner = findById(doc, "groupCallBanner");
            assertNotNull(dir + " banner", banner);
            assertEquals("gone", banner.getAttributeNS(ANDROID, "visibility"));
            assertEquals("@id/liveLocationBanner", banner.getAttributeNS(APP, "layout_constraintTop_toBottomOf"));

            Element text = findById(doc, "groupCallBannerText");
            assertNotNull(dir + " banner text", text);
            assertEquals("polite", text.getAttributeNS(ANDROID, "accessibilityLiveRegion"));
            assertFalse("banner text must wrap at 200% font scale",
                    text.hasAttributeNS(ANDROID, "maxLines") || text.hasAttributeNS(ANDROID, "singleLine"));

            Element audio = findById(doc, "groupCallJoinAudio");
            Element video = findById(doc, "groupCallJoinVideo");
            assertNotNull(dir + " audio action", audio);
            assertNotNull(dir + " video action", video);
            assertTrue(audio.getTagName().endsWith("MaterialButton"));
            assertTrue(video.getTagName().endsWith("MaterialButton"));
            assertEquals("@dimen/min_touch_target", audio.getAttributeNS(ANDROID, "minHeight"));
            assertEquals("@dimen/min_touch_target", video.getAttributeNS(ANDROID, "minHeight"));
            assertEquals("@string/group_call_join_audio", audio.getAttributeNS(ANDROID, "text"));
            assertEquals("@string/group_call_join_video", video.getAttributeNS(ANDROID, "text"));
            assertFalse(audio.hasAttributeNS(ANDROID, "maxLines"));
            assertFalse(video.hasAttributeNS(ANDROID, "maxLines"));

            Element search = findById(doc, "chatSearchBar");
            assertNotNull(dir + " search bar", search);
            assertEquals("@id/groupCallBanner", search.getAttributeNS(APP, "layout_constraintTop_toBottomOf"));
        }
    }

    @Test
    public void bannerAndJoinStringsExistInEnglishAndVietnamese() throws Exception {
        Document en = parse(resDir().resolve("values").resolve("strings_group_call.xml"));
        Document vi = parse(resDir().resolve("values-vi").resolve("strings_group_call.xml"));
        Element enPlural = findPlural(en, "group_call_active_banner");
        Element viPlural = findPlural(vi, "group_call_active_banner");
        assertNotNull(enPlural);
        assertNotNull(viPlural);
        assertNotNull(item(enPlural, "one"));
        assertNotNull(item(enPlural, "other"));
        assertTrue(item(enPlural, "other").getTextContent().contains("%1$d"));
        assertTrue(item(enPlural, "other").getTextContent().contains("Group call in progress"));
        assertNotNull(item(viPlural, "other"));
        assertTrue(item(viPlural, "other").getTextContent().contains("Cuộc gọi nhóm đang diễn ra"));
        assertTrue(item(viPlural, "other").getTextContent().contains("%1$d"));

        for (String key : new String[]{"group_call_join_audio", "group_call_join_video"}) {
            String enValue = findString(en, key);
            String viValue = findString(vi, key);
            assertNotNull(key + " en", enValue);
            assertNotNull(key + " vi", viValue);
            assertFalse(key + " must be translated", enValue.equals(viValue));
        }

        Document enInfo = parse(resDir().resolve("values").resolve("strings_group_info.xml"));
        Document viInfo = parse(resDir().resolve("values-vi").resolve("strings_group_info.xml"));
        for (String key : new String[]{"group_info_join_voice", "group_info_join_video"}) {
            Element enJoin = findPlural(enInfo, key);
            Element viJoin = findPlural(viInfo, key);
            assertNotNull(key + " en", enJoin);
            assertNotNull(key + " vi", viJoin);
            assertTrue(item(enJoin, "other").getTextContent().contains("%1$d"));
            assertTrue(item(viJoin, "other").getTextContent().contains("%1$d"));
        }
    }

    @Test
    public void chatFragmentWiresDiscoveryPollingAndMediaAwareJoinActions() throws Exception {
        String chat = readSource("com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(chat.contains("binding.groupCallJoinAudio.setOnClickListener(v -> startGroupCall(false))"));
        assertTrue(chat.contains("binding.groupCallJoinVideo.setOnClickListener(v -> startGroupCall(true))"));
        assertTrue(chat.contains("GroupCallActivity.start(requireContext(), conversationId, video)"));
        assertTrue(chat.contains("GroupCallDiscoveryPolicy.shouldShowBanner("));
        assertTrue(chat.contains("GroupCallDiscoveryPolicy.shouldPoll("));
        assertTrue(chat.contains("groupInfoRepository.activeCall(conversationId)"));
        assertTrue(chat.contains("R.plurals.group_call_active_banner"));
        assertTrue("banner text must be guarded against repeated live-region updates",
                chat.contains("GroupCallDiscoveryPolicy.shouldUpdateBannerText(groupCallBannerText, text)"));
        assertTrue(chat.contains("groupCallBannerText = null;"));
        assertTrue("hidden banner should only flip visibility when needed",
                chat.contains("binding.groupCallBanner.getVisibility() != View.GONE"));
        assertTrue(chat.contains("syncGroupCallPolling();"));
        assertTrue(chat.contains("stopGroupCallPolling();"));
        int onPause = chat.indexOf("@Override public void onPause()");
        int onResume = chat.indexOf("@Override public void onResume()");
        assertTrue(onPause >= 0 && onResume >= 0);
        assertTrue("onPause must stop discovery polling",
                chat.indexOf("stopGroupCallPolling();", onPause) > onPause);
        assertTrue("onResume must immediately restart discovery polling",
                chat.indexOf("syncGroupCallPolling();", onResume) > onResume);
    }

    @Test
    public void groupInfoJoinsWithActiveMediaTypeAndRefreshesWhileVisible() throws Exception {
        String actions = readSource("com/nexachat/feature/group/service/GroupInfoActions.java");
        int joinStart = actions.indexOf("ui.joinCall.setOnClickListener");
        assertTrue(joinStart >= 0);
        int joinEnd = actions.indexOf(";", joinStart);
        String joinHandler = actions.substring(joinStart, joinEnd);
        assertFalse("generic join must not be hard-coded to audio-only",
                joinHandler.contains(", false)"));
        assertTrue(joinHandler.contains("joinAsVideo()"));
        assertTrue(actions.contains("GroupInfoCallStatus.resolve("));
        assertTrue(actions.contains("R.plurals.group_info_join_video"));
        assertTrue(actions.contains("R.plurals.group_info_join_voice"));
        assertTrue(actions.contains("model.activeCall().observe("));
        assertTrue(actions.contains("model.startActiveCallPolling()"));
        assertTrue(actions.contains("model.stopActiveCallPolling()"));

        String fragment = readSource("com/nexachat/feature/group/ui/GroupDetailFragment.java");
        assertTrue(fragment.contains("infoActions.onResumed()"));
        assertTrue(fragment.contains("infoActions.onPaused()"));

        String viewModel = readSource("com/nexachat/feature/group/viewmodel/GroupInfoViewModel.java");
        assertTrue(viewModel.contains("void startActiveCallPolling()"));
        assertTrue(viewModel.contains("void stopActiveCallPolling()"));
        assertTrue(viewModel.contains("groups.activeCall(id)"));
        assertTrue(viewModel.contains("GroupCallDiscoveryPolicy.POLL_INTERVAL_MS"));

        Document detail = parse(resDir().resolve("layout").resolve("fragment_group_detail.xml"));
        Element join = findById(detail, "joinCall");
        assertNotNull(join);
        assertEquals("@dimen/min_touch_target", join.getAttributeNS(ANDROID, "minHeight"));
    }

    @Test
    public void activeCallPollingAdaptsToStompConnectionAndRealtimeEvents() throws Exception {
        String chat = readSource("com/nexachat/feature/chat/ui/ChatFragment.java");
        assertFalse("UI layering guard forbids injecting RealtimeSession into ChatFragment",
                chat.contains("@Inject com.nexachat.core.network.stomp.RealtimeSession"));
        assertTrue("chat must observe STOMP connection state from its ViewModel",
                chat.contains("viewModel.getRealtimeConnected().observe("));
        assertTrue(chat.contains("onGroupCallRealtimeChanged"));
        assertTrue(chat.contains("GroupCallRealtimeCadence"));
        assertTrue("chat poll reschedule must use the cadence-aware interval",
                chat.contains("groupCallRealtimeCadence.currentIntervalMs()"));
        assertTrue("chat must prime the cadence from the current STOMP state",
                chat.contains("groupCallRealtimeCadence.onConnectionState(realtimeConnected)"));
        assertTrue("chat must keep applying GROUP_CALL_UPDATED store changes immediately",
                chat.contains("groupCallEvents.observe(conversationId)"));
        int stop = chat.indexOf("private void stopGroupCallPolling()");
        int stopEnd = chat.indexOf("\n    }", stop);
        assertTrue(stop >= 0 && stopEnd > stop);
        String stopBody = chat.substring(stop, stopEnd);
        assertTrue("stop must reset the cadence state",
                stopBody.contains("groupCallRealtimeCadence.reset()"));
        assertTrue("stop must remove pending poll callbacks",
                stopBody.contains("groupCallHandler.removeCallbacks(groupCallPoll)"));
        assertTrue("stop must dispose the group-call store subscription",
                stopBody.contains("groupCallStoreSub.dispose()"));

        String chatViewModel = readSource("com/nexachat/feature/chat/viewmodel/ChatViewModel.java");
        assertTrue("ChatViewModel owns the STOMP state observation",
                chatViewModel.contains("session.getIsOpen()"));
        assertTrue(chatViewModel.contains("getRealtimeConnected()"));
        assertTrue(chatViewModel.contains("realtimeConnected.setValue(webSocketOpen)"));

        String viewModel = readSource("com/nexachat/feature/group/viewmodel/GroupInfoViewModel.java");
        assertTrue("group info must inject STOMP state and the group-call store",
                viewModel.contains("RealtimeSession realtimeSession")
                        && viewModel.contains("GroupCallEvents groupCallEvents"));
        assertTrue(viewModel.contains("realtimeSession.getIsOpen()"));
        assertTrue(viewModel.contains("realtimeSession.getEvents()"));
        assertTrue(viewModel.contains("realtimeCadence.onConnectionState(connected)"));
        assertTrue(viewModel.contains("ChatEvent.GroupCallUpdated"));
        assertTrue("group info must stop the ticker explicitly",
                viewModel.contains("pollTicker.dispose()"));
    }

    private static Path resDir() {
        for (Path candidate : new Path[]{
                Path.of("src/main/res"), Path.of("app/src/main/res"),
                Path.of("android/app/src/main/res")}) {
            if (Files.isDirectory(candidate)) return candidate;
        }
        throw new AssertionError("Could not locate res directory");
    }

    private static String readSource(String relative) throws Exception {
        for (Path prefix : new Path[]{
                Path.of("src/main/java"), Path.of("app/src/main/java"),
                Path.of("android/app/src/main/java")}) {
            Path file = prefix.resolve(relative);
            if (Files.isRegularFile(file)) {
                return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing source " + relative);
    }

    private static Document parse(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file.toFile());
    }

    private static Element findById(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String value = element.getAttributeNS(ANDROID, "id");
            if (value.endsWith("/" + id)) return element;
        }
        return null;
    }

    private static Element findPlural(Document document, String name) {
        NodeList nodes = document.getElementsByTagName("plurals");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttribute("name"))) return element;
        }
        return null;
    }

    private static Element item(Element plural, String quantity) {
        NodeList nodes = plural.getElementsByTagName("item");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (quantity.equals(element.getAttribute("quantity"))) return element;
        }
        return null;
    }

    private static String findString(Document document, String name) {
        NodeList nodes = document.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttribute("name"))) return element.getTextContent();
        }
        return null;
    }
}
