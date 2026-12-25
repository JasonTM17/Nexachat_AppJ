package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
/** Layout, accessibility, string-parity and wiring contracts for the Shorts feed tabs. */
public final class ShortVideoFeedTabsContractTest {
    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";

    private File resDir;

    @Before
    public void setUp() {
        File[] candidates = new File[] {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"),
                new File("../app/src/main/res")
        };
        for (File candidate : candidates) {
            if (candidate.isDirectory() && new File(candidate, "layout/fragment_short_video.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void tabsAreCenteredSegmentedGlassControlWithAccessibleSelectedState() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        Element scroll = findById(doc, "clipFeedTabsScroll");
        Element tabs = findById(doc, "clipFeedTabs");
        assertNotNull(scroll);
        assertNotNull(tabs);
        assertEquals("HorizontalScrollView", scroll.getTagName());
        assertEquals("wrap_content", android(scroll, "layout_width"));
        assertEquals("center_horizontal", android(scroll, "layout_gravity"));
        assertEquals("none", android(scroll, "scrollbars"));
        assertEquals("@drawable/bg_short_video_feed_tabs_track", android(tabs, "background"));
        assertEquals("@string/short_video_feed_tabs", android(tabs, "contentDescription"));

        Element following = findById(doc, "clipTabFollowing");
        Element forYou = findById(doc, "clipTabForYou");
        assertNotNull(following);
        assertNotNull(forYou);
        assertEquals("@string/short_video_tab_following", android(following, "text"));
        assertEquals("@string/short_video_tab_for_you", android(forYou, "text"));
        for (Element tab : List.of(following, forYou)) {
            assertEquals("TextView", tab.getTagName());
            assertEquals("true", android(tab, "clickable"));
            assertEquals("true", android(tab, "focusable"));
            assertEquals("@drawable/bg_short_video_feed_tab", android(tab, "background"));
            assertEquals("@dimen/min_touch_target", android(tab, "minWidth"));
            assertEquals("@dimen/min_touch_target", android(tab, "minHeight"));
            assertEquals("@color/short_video_feed_tab_text", android(tab, "textColor"));
            assertEquals("?attr/textAppearanceTitleSmall", android(tab, "textAppearance"));
            assertEquals("wrap_content", android(tab, "layout_width"));
            assertEquals("wrap_content", android(tab, "layout_height"));
            assertFalse("labels must not be clipped with ellipsize", tab.hasAttributeNS(NS_ANDROID, "ellipsize"));
            assertFalse("labels must not be truncated to one line", tab.hasAttributeNS(NS_ANDROID, "maxLines"));
        }
        NodeList children = tabs.getChildNodes();
        int followingAt = -1;
        int forYouAt = -1;
        int index = 0;
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() != Node.ELEMENT_NODE) continue;
            Element child = (Element) node;
            String id = android(child, "id");
            if ("@+id/clipTabFollowing".equals(id)) followingAt = index;
            if ("@+id/clipTabForYou".equals(id)) forYouAt = index;
            index++;
        }
        assertTrue("Following sits left of For You like TikTok", followingAt == 0 && forYouAt == 1);
    }

    @Test
    public void headerStacksToolbarAndTabsForFallbackLayouts() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        Element header = findById(doc, "clipHeader");
        assertEquals("LinearLayout", header.getTagName());
        assertEquals("vertical", android(header, "orientation"));
        Element bar = null;
        Element tabsScroll = null;
        int elementIndex = 0;
        for (int i = 0; i < header.getChildNodes().getLength(); i++) {
            Node node = header.getChildNodes().item(i);
            if (node.getNodeType() != Node.ELEMENT_NODE) continue;
            Element child = (Element) node;
            if ("clipHeaderBar".equals(idName(child))) {
                bar = child;
                elementIndex++;
            } else if ("clipFeedTabsScroll".equals(idName(child))) {
                tabsScroll = child;
                elementIndex++;
            }
        }
        assertNotNull("clipHeaderBar must be the first header row", bar);
        assertNotNull("tabs must stay a direct sibling below the toolbar in fallback layouts", tabsScroll);
        assertEquals(2, elementIndex);
        assertEquals("FrameLayout", bar.getTagName());
        assertNotNull(findById(bar, "clipToolbar"));
        assertNotNull(findById(bar, "clipOverlayBack"));
        assertNotNull(findById(bar, "clipMute"));
        assertEquals(1, countDescendantsWithId(bar, "clipToolbar"));
        assertEquals(0, countDescendantsWithId(bar, "clipFeedTabsScroll"));
        assertEquals("Tabs are moved inline only by arrangeOverlayHeaderTabs",
                0, countDescendantsWithId(header, "clipOverlayTitle"));
    }

    @Test
    public void tabResourcesUseShortsDesignTokensWithoutHardcodedHex() throws Exception {
        String layout = read("layout/fragment_short_video.xml");
        int headerStart = layout.indexOf("android:id=\"@+id/clipHeader\"");
        int bodyStart = layout.indexOf("android:id=\"@+id/clipBody\"");
        assertTrue(headerStart > 0 && bodyStart > headerStart);
        String header = layout.substring(headerStart, bodyStart);
        assertFalse("Shorts header tabs must not hardcode hex colors",
                header.matches("(?s).*#[0-9A-Fa-f]{3,8}.*"));
        String track = read("drawable/bg_short_video_feed_tabs_track.xml");
        assertEquals("shape", parse("drawable/bg_short_video_feed_tabs_track.xml").getDocumentElement().getTagName());
        assertTrue(track.contains("@color/nexa_short_video_glass"));
        assertTrue(track.contains("@color/nexa_short_video_glass_stroke"));
        assertTrue(track.contains("@dimen/corner_full"));
        String tab = read("drawable/bg_short_video_feed_tab.xml");
        assertEquals("ripple", parse("drawable/bg_short_video_feed_tab.xml").getDocumentElement().getTagName());
        assertTrue(tab.contains("@color/nexa_short_video_tab_selected"));
        assertTrue(tab.contains("@color/nexa_short_video_tab_focus"));
        assertTrue(tab.contains("@color/nexa_short_video_control_ripple"));
        assertTrue("focus state must be visible for D-pad/keyboard users",
                tab.contains("android:state_focused=\"true\""));
        String text = read("color/short_video_feed_tab_text.xml");
        assertTrue(text.contains("@color/nexa_on_media_meta"));
        assertTrue(text.contains("@color/nexa_short_video_muted_text"));
        assertTrue(text.contains("android:state_selected=\"true\""));
        assertTrue(text.contains("android:state_focused=\"true\""));
        String colors = read("values/colors_nexachat.xml");
        assertTrue(colors.contains("nexa_short_video_tab_selected"));
        assertTrue(colors.contains("nexa_short_video_tab_focus"));
    }

    @Test
    public void tabsUseEnglishAndVietnameseCopyMatchingWebShorts() throws Exception {
        assertEquals("Short video feed", stringValue("values/strings_short_video.xml", "short_video_feed_tabs"));
        assertEquals("Following", stringValue("values/strings_short_video.xml", "short_video_tab_following"));
        assertEquals("For you", stringValue("values/strings_short_video.xml", "short_video_tab_for_you"));
        assertEquals("No short videos from people you follow yet.",
                stringValue("values/strings_short_video.xml", "short_video_empty_following"));
        assertEquals("Watch For You",
                stringValue("values/strings_short_video.xml", "short_video_empty_following_action"));
        assertEquals("Nguồn video ngắn", stringValue("values-vi/strings_short_video.xml", "short_video_feed_tabs"));
        assertEquals("Đang theo dõi", stringValue("values-vi/strings_short_video.xml", "short_video_tab_following"));
        assertEquals("Dành cho bạn", stringValue("values-vi/strings_short_video.xml", "short_video_tab_for_you"));
        assertEquals("Chưa có video ngắn từ người bạn đang theo dõi.",
                stringValue("values-vi/strings_short_video.xml", "short_video_empty_following"));
        assertEquals("Xem Dành cho bạn",
                stringValue("values-vi/strings_short_video.xml", "short_video_empty_following_action"));
    }

    @Test
    public void fragmentWiresTabsAccessibilityAndInlineOverlayPlacement() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("A11yContainerRules.suppressFocusTarget(binding.clipFeedTabsScroll);"));
        assertTrue(fragment.contains("ViewCompat.setAccessibilityHeading(binding.clipFeedTabs, true);"));
        assertTrue(fragment.contains("info.setSelected(host.isSelected());"));
        assertTrue(fragment.contains("AccessibilityNodeInfoCompat.CollectionInfoCompat.obtain("));
        assertTrue(fragment.contains("AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain("));
        assertTrue(fragment.contains("ShortVideoFeedPolicy.applyTabSelection("));
        assertTrue(fragment.contains("KeyEvent.KEYCODE_DPAD_LEFT"));
        assertTrue(fragment.contains("KeyEvent.KEYCODE_DPAD_RIGHT"));
        assertTrue(fragment.contains("ShortVideoFeedPolicy.moveTab(tabIndex, direction)"));
        assertTrue(fragment.contains("ShortVideoFeedPolicy.modeForTab(tabIndex)"));
        assertTrue(fragment.contains("private void arrangeOverlayHeaderTabs()"));
        assertTrue(fragment.contains("binding.clipHeaderBar.addView(binding.clipFeedTabsScroll, tabsParams);"));
        assertTrue(fragment.contains("parentGroup.removeView(binding.clipFeedTabsScroll);"));
        assertTrue(fragment.contains("FrameLayout.LayoutParams tabsParams = new FrameLayout.LayoutParams("));
        assertTrue(fragment.contains("wrap, wrap, Gravity.CENTER);"));
        assertTrue(fragment.contains("arrangeOverlayHeaderTabs();"));
    }

    @Test
    public void modeSwitchResetsFeedPoolAndCommentsBeforeLoadingNewMode() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String switchBody = methodBody(fragment, "private void switchFeedMode(");
        assertTrue(switchBody.contains("if (commentsShowing()) dismissComments();"));
        assertTrue(switchBody.contains("feedEpoch.next();"));
        assertTrue(switchBody.contains("cancelSelectionValidation();"));
        assertTrue(switchBody.contains("requests.clear();"));
        assertTrue(switchBody.contains("scrubberHandler.removeCallbacks(scrubberTick);"));
        assertTrue(switchBody.contains("cancelAvatarPrefetch();"));
        assertTrue(switchBody.contains("reactionsInFlight.clear();"));
        assertTrue(switchBody.contains("history.resetForMode(next);"));
        assertTrue(switchBody.contains("loadedPosts.clear();"));
        assertTrue(switchBody.contains("windowIds.clear();"));
        assertTrue(switchBody.contains("windowUrls.clear();"));
        assertTrue(switchBody.contains("index = -1;"));
        assertTrue(switchBody.contains("selected = null;"));
        assertTrue(switchBody.contains("openedViaDeepLink = false;"));
        assertTrue(switchBody.contains("resetViewCaches();"));
        assertTrue(switchBody.contains("confirmedLastId = null;"));
        assertTrue(switchBody.contains("pagerAdapter.setActivePostId(null);"));
        assertTrue(switchBody.contains("pagerAdapter.submitList(new ArrayList<>());"));
        assertTrue(switchBody.contains("clearClip(R.string.short_video_loading);"));
        assertTrue(switchBody.contains("syncFeedTabs();"));
        assertTrue(switchBody.contains("if (signedIn) {"));
        assertTrue(switchBody.contains("loadPage();"));
        assertTrue(switchBody.contains("load();"));
    }

    @Test
    public void pageAndDetailRequestsCarryFollowingModeAndIgnoreStaleResponses() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains(
                "repository.listShortVideos(PAGE_SIZE, cursor, ShortVideoFeedPolicy.followingOnly(mode))"));
        assertTrue(fragment.contains("final FeedMode mode = history.mode;"));
        int guards = occurrences(fragment,
                "if (!feedEpoch.isCurrent(epoch) || mode != history.mode || binding == null) return;");
        assertTrue("load and page callbacks must all guard epoch+mode; found " + guards,
                guards >= 3);
        String confirmLast = methodBody(fragment, "private void confirmLastClip()");
        assertTrue("confirmLastClip must guard generation, epoch, mode, binding, and selected clip",
                occurrences(confirmLast, "if (!isCurrentConfirmLast(generation, epoch, mode, clipId)) return;") == 2);
        String confirmGuard = methodBody(fragment, "private boolean isCurrentConfirmLast(");
        assertTrue(confirmGuard.contains("generation == confirmLastGeneration"));
        assertTrue(confirmGuard.contains("feedEpoch.isCurrent(epoch)"));
        assertTrue(confirmGuard.contains("mode == history.mode"));
        assertTrue(confirmGuard.contains("binding != null"));
        assertTrue(confirmGuard.contains("clipId.equals(selected)"));
        String validate = methodBody(fragment, "private void validateSelected()");
        assertTrue(validate.contains("!isCurrentSelection(generation, id) || !feedEpoch.isCurrent(epoch)"));
        assertTrue(validate.contains("|| mode != history.mode) return;"));
        assertTrue(validate.contains("final int epoch = feedEpoch.current();"));
        String page = methodBody(fragment, "private void loadPage()");
        assertTrue(page.contains("if (!feedEpoch.isCurrent(epoch) || mode != history.mode || binding == null) return;"));
        assertTrue(page.contains("requestFailed(error, this::loadPage, true);"));
        assertTrue("empty pages that still carry a cursor are skipped with a bound",
                page.contains("ShortVideoFeedPolicy.MAX_EMPTY_PAGES"));
        assertTrue(page.contains("showExhausted();"));
        assertTrue("mid-list final pages must not flash the end status",
                page.contains("else if (visible != null && index >= loadedPosts.size() - 1) {"));
        assertTrue(page.contains("if (appended) confirmedLastId = null;"));
        assertTrue("the last clip confirms once and then keeps the end status",
                page.contains("if (!visible.id().equals(confirmedLastId)) confirmLastClip();"));
        assertTrue(confirmLast.contains("confirmedLastId = clipId;"));
    }

    @Test
    public void followingEmptyStateOffersLocalizedMessageActionAndRetryHandlesRateLimit() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String exhausted = methodBody(fragment, "private void showExhausted()");
        assertTrue(exhausted.contains("clearClip(history.exhaustedStatus());"));
        assertTrue(exhausted.contains("ShortVideoFeedPolicy.showsFollowingEmptyAction("));
        assertTrue(exhausted.contains("showAction(R.string.short_video_empty_following_action,"));
        assertTrue(exhausted.contains("() -> switchFeedMode(FeedMode.FOR_YOU));"));
        String failed = methodBody(fragment, "private void requestFailed(Throwable error, Runnable retry, boolean paging)");
        assertTrue(failed.contains("failure.isRateLimited()"));
        assertTrue(failed.contains("R.string.short_video_rate_limited"));
        assertTrue(failed.contains("showAction(R.string.action_retry, retry);"));
        assertTrue(failed.contains("failure.getStatus() == 401"));
    }

    @Test
    public void modeSurvivesRotationViaStateAndDeepLinksResolveOnlyInForYou() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("private static final String ARG_FEED_MODE = \"clipFeedMode\";"));
        assertTrue(fragment.contains("state.putString(ARG_FEED_MODE, history.mode.wire());"));
        assertTrue(fragment.contains("ShortVideoFeedPolicy.resolveLaunchMode(freshOpen, hasArgDeepLink,"));
        assertTrue(fragment.contains("ShortVideoFeedPolicy.resolvesDeepLink(argPostId, history.mode)"));
        assertTrue(fragment.contains("feedEpoch.next();"));
        assertTrue("comments sheet + subscriptions must be released with the view",
                fragment.contains("syncRequests.clear();"));
        assertTrue(fragment.contains("requests.clear();"));
        assertTrue(fragment.contains("pool.release();"));
    }

    @Test
    public void deepLinkArgumentIsResolvedOnceAndRecreatedViewsDropDeepLinkChrome() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("private static final String ARG_LAUNCH_RESOLVED = \"clipLaunchResolved\";"));
        assertTrue(fragment.contains("boolean restored = state != null;"));
        assertTrue(fragment.contains("history.launchResolved = state.getBoolean(ARG_LAUNCH_RESOLVED, true);"));
        assertTrue(fragment.contains(
                "boolean freshOpen = ShortVideoFeedPolicy.isFreshLaunch(restored, history.launchResolved);"));
        int modeResolveAt = fragment.indexOf(
                "ShortVideoFeedPolicy.resolveLaunchMode(freshOpen, hasArgDeepLink,");
        int consumedAt = fragment.indexOf("history.launchResolved = true;", modeResolveAt);
        assertTrue("launch mode must resolve before the deep-link marker is consumed",
                modeResolveAt > 0 && consumedAt > modeResolveAt);
        assertTrue(fragment.contains("state.putBoolean(ARG_LAUNCH_RESOLVED, history.launchResolved);"));
        assertTrue("deep-link selection only applies on a truly fresh launch",
                fragment.contains("if (initial == null && freshOpen"));
        assertTrue(fragment.contains(
                "openedViaDeepLink = ShortVideoFeedPolicy.openedViaDeepLink(freshOpen, initial);"));
        assertFalse("restored selected id alone must not mark the view as deep-link opened",
                fragment.contains("openedViaDeepLink = initial != null && !initial.isBlank();"));
        String switchBody = methodBody(fragment, "private void switchFeedMode(");
        assertFalse("switching feed tabs keeps the launch consumed", switchBody.contains("launchResolved"));
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }

    private String read(String relative) throws Exception {
        return Files.readString(new File(resDir, relative).toPath(), StandardCharsets.UTF_8);
    }

    private static String android(Element element, String name) {
        return element.getAttributeNS(NS_ANDROID, name);
    }

    private static String idName(Element element) {
        String id = android(element, "id");
        return id.startsWith("@+id/") ? id.substring(5) : id;
    }

    private static int countDescendantsWithId(Element root, String target) {
        NodeList nodes = root.getElementsByTagName("*");
        int count = 0;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (target.equals(idName(node))) count++;
        }
        return count;
    }

    private static Element findById(Node root, String target) {
        if (root instanceof Element element && target.equals(idName(element))) {
            return element;
        }
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Element found = findById(children.item(i), target);
            if (found != null) return found;
        }
        return null;
    }

    private String stringValue(String relative, String name) throws Exception {
        Document strings = parse(relative);
        NodeList nodes = strings.getElementsByTagName("string");
        for (int index = 0; index < nodes.getLength(); index++) {
            Element node = (Element) nodes.item(index);
            if (name.equals(node.getAttribute("name"))) {
                return node.getTextContent().trim();
            }
        }
        throw new AssertionError("Missing string " + name + " in " + relative);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(needle, from);
            if (at < 0) return count;
            count++;
            from = at + needle.length();
        }
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        if (start < 0) throw new AssertionError("Missing method " + signature);
        int open = source.indexOf('{', start);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return source.substring(open, i + 1);
        }
        throw new AssertionError("Unbalanced method " + signature);
    }

    private static String source(String relative) throws Exception {
        for (String prefix : new String[]{"", "app/", "android/app/", "../app/"}) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return Files.readString(candidate.toPath(), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
