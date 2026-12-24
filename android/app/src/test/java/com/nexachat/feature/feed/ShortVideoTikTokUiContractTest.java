package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
import org.w3c.dom.NodeList;
/** Guards the TikTok-style immersive Shorts overlay, heart/progress controls and dock hiding. */
public final class ShortVideoTikTokUiContractTest {
    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String NS_APP = "http://schemas.android.com/apk/res-auto";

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
    public void overlayLayoutProvidesGlassTopBarLikeRailAndHeartBurst() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        for (String id : List.of(
                "clipOverlayBack", "clipHeaderBar", "clipFeedTabsScroll", "clipFeedTabs",
                "clipTabFollowing", "clipTabForYou", "clipLikeButton", "clipReactionCount",
                "clipCommentButton", "clipCommentCount", "clipAvatarFrame", "clipLikeGroup",
                "clipCommentGroup", "clipShareGroup", "clipOriginalGroup", "clipShareLabel",
                "clipOriginalLabel")) {
            assertNotNull("fragment_short_video.xml missing #" + id, findById(doc, id));
        }
        Element back = findById(doc, "clipOverlayBack");
        assertEquals("@drawable/bg_short_video_glass_button", back.getAttributeNS(NS_ANDROID, "background"));
        assertEquals("@dimen/min_touch_target", back.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("@dimen/min_touch_target", back.getAttributeNS(NS_ANDROID, "layout_height"));
        assertEquals("@string/cd_back", back.getAttributeNS(NS_ANDROID, "contentDescription"));
        assertNull("clipOverlayTitle is intentionally replaced by the feed tabs",
                findById(doc, "clipOverlayTitle"));
        Element tabsScroll = findById(doc, "clipFeedTabsScroll");
        assertEquals("HorizontalScrollView", tabsScroll.getTagName());
        assertEquals("wrap_content", tabsScroll.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("center_horizontal", tabsScroll.getAttributeNS(NS_ANDROID, "layout_gravity"));
        Element feedTabs = findById(doc, "clipFeedTabs");
        assertEquals("@drawable/bg_short_video_feed_tabs_track",
                feedTabs.getAttributeNS(NS_ANDROID, "background"));
        assertEquals("@string/short_video_feed_tabs",
                feedTabs.getAttributeNS(NS_ANDROID, "contentDescription"));
        Element followingTab = findById(doc, "clipTabFollowing");
        Element forYouTab = findById(doc, "clipTabForYou");
        assertEquals("@string/short_video_tab_following",
                followingTab.getAttributeNS(NS_ANDROID, "text"));
        assertEquals("@string/short_video_tab_for_you",
                forYouTab.getAttributeNS(NS_ANDROID, "text"));
        NodeList tabViews = feedTabs.getElementsByTagName("TextView");
        assertEquals(2, tabViews.getLength());
        assertEquals("@+id/clipTabFollowing",
                ((Element) tabViews.item(0)).getAttributeNS(NS_ANDROID, "id"));
        assertEquals("@+id/clipTabForYou",
                ((Element) tabViews.item(1)).getAttributeNS(NS_ANDROID, "id"));
        for (Element tab : List.of(followingTab, forYouTab)) {
            assertEquals("@drawable/bg_short_video_feed_tab",
                    tab.getAttributeNS(NS_ANDROID, "background"));
            assertEquals("@dimen/min_touch_target",
                    tab.getAttributeNS(NS_ANDROID, "minWidth"));
            assertEquals("@dimen/min_touch_target",
                    tab.getAttributeNS(NS_ANDROID, "minHeight"));
            assertEquals("true", tab.getAttributeNS(NS_ANDROID, "clickable"));
            assertEquals("true", tab.getAttributeNS(NS_ANDROID, "focusable"));
            assertEquals("@color/short_video_feed_tab_text",
                    tab.getAttributeNS(NS_ANDROID, "textColor"));
        }
        Element mute = findById(doc, "clipMute");
        assertEquals("@drawable/bg_short_video_glass_button", mute.getAttributeNS(NS_ANDROID, "background"));
        Element ring = findById(doc, "clipAvatarFrame");
        assertEquals("@drawable/bg_short_video_avatar_ring", ring.getAttributeNS(NS_ANDROID, "background"));
        Element like = findById(doc, "clipLikeButton");
        assertEquals("@drawable/ic_heart_outline", like.getAttributeNS(NS_ANDROID, "src"));
        assertEquals("@drawable/bg_short_video_glass_button", like.getAttributeNS(NS_ANDROID, "background"));
        assertEquals("@dimen/min_touch_target", like.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("@dimen/min_touch_target", like.getAttributeNS(NS_ANDROID, "layout_height"));
        assertEquals("@string/short_video_like_cd", like.getAttributeNS(NS_ANDROID, "contentDescription"));
        Element comment = findById(doc, "clipCommentButton");
        assertEquals("@drawable/bg_short_video_glass_button", comment.getAttributeNS(NS_ANDROID, "background"));
        assertEquals("@string/short_video_share_label",
                findById(doc, "clipShareLabel").getAttributeNS(NS_ANDROID, "text"));
        assertEquals("@string/short_video_original_label",
                findById(doc, "clipOriginalLabel").getAttributeNS(NS_ANDROID, "text"));

        Document page = parse("layout/item_short_video_page.xml");
        Element burst = findById(page, "reelPageHeartBurst");
        assertNotNull(burst);
        assertEquals("@drawable/ic_heart_filled", burst.getAttributeNS(NS_ANDROID, "src"));
        assertEquals("@color/nexa_short_video_like", burst.getAttributeNS(NS_APP, "tint"));
        assertEquals("@drawable/bg_short_video_glass_button",
                findById(page, "reelPagePlayPause").getAttributeNS(NS_ANDROID, "background"));
    }

    @Test
    public void scrubberUsesThinTrackThumbAndTouchTarget() throws Exception {
        Document doc = parse("layout/fragment_short_video.xml");
        Element scrubber = findById(doc, "clipScrubber");
        assertNotNull(scrubber);
        assertEquals("SeekBar", scrubber.getTagName());
        assertEquals("@drawable/short_video_scrubber_track",
                scrubber.getAttributeNS(NS_ANDROID, "progressDrawable"));
        assertEquals("@drawable/short_video_scrubber_thumb", scrubber.getAttributeNS(NS_ANDROID, "thumb"));
        assertEquals("@dimen/min_touch_target", scrubber.getAttributeNS(NS_ANDROID, "layout_height"));
        assertEquals("@dimen/min_touch_target", scrubber.getAttributeNS(NS_ANDROID, "minHeight"));
        assertEquals("@string/short_video_scrubber_cd",
                scrubber.getAttributeNS(NS_ANDROID, "contentDescription"));
    }

    @Test
    public void fragmentWiresTikTokOverlayControlsAndHeartState() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("binding.clipOverlayBack.setOnClickListener(ignored -> leaveShorts());"));
        assertTrue(fragment.contains("if (!controller.navigateUp()) {"));
        assertTrue(fragment.contains("controller.navigate(R.id.inboxFragment);"));
        assertTrue(fragment.contains("binding.clipLikeButton.setOnClickListener(ignored -> toggleLike());"));
        assertTrue(fragment.contains("toggleReelReaction(post, \"❤️\");"));
        assertTrue(fragment.contains("pagerAdapter.openReactionPicker();"));
        assertTrue(fragment.contains("AccessibilityActionCompat.ACTION_LONG_CLICK"));
        assertTrue(fragment.contains("R.drawable.ic_heart_filled"));
        assertTrue(fragment.contains("R.drawable.ic_heart_outline"));
        assertTrue(fragment.contains("R.string.short_video_unlike_cd"));
        assertTrue(fragment.contains("R.string.short_video_like_cd"));
        assertTrue(fragment.contains("ShortVideoFormat.compactCount(total)"));
        assertTrue(fragment.contains("ShortVideoFormat.compactCount(post.commentCount())"));
        assertTrue(fragment.contains("binding.clipCommentCount.setOnClickListener"));
        assertTrue(fragment.contains("applyOverlayInsets(canvas, binding.clipHeader, binding.clipSide, binding.clipScrubber);"));
        assertTrue(fragment.contains("arrangeOverlayHeaderTabs();"));
        assertTrue(fragment.contains("ViewCompat.setAccessibilityHeading(binding.clipFeedTabs, true);"));
        assertTrue(fragment.contains("ShortVideoFeedPolicy.applyTabSelection("));
        assertTrue(fragment.contains("binding.clipToolbar.setVisibility(View.GONE);"));
        assertTrue(fragment.contains("arrangeCompactRail();"));
        assertTrue(fragment.contains("ShortVideoLayoutPolicy.useCompactRail("));
        assertTrue(fragment.contains("overlayRailColumn.setVisibility(empty ? View.GONE : View.VISIBLE);"));
        assertTrue("scrubber must be reparented above the bottom scrim",
                fragment.contains("canvas.addView(binding.clipScrubber"));
        assertTrue("non-overlay layouts must tolerate ScrollView.LayoutParams on clipSide",
                fragment.contains("raw instanceof ViewGroup.MarginLayoutParams"));
    }

    @Test
    public void immersiveShortsHidesTheHostDockAndOwnsItsInsets() throws Exception {
        String host = source("src/main/java/com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue(host.contains("boolean shortVideoImmersive = isShortVideoImmersive(currentDestinationId);"));
        assertTrue(host.contains(
                "BottomNavPolicy.shouldShowBottomNav(currentDestinationId, shortVideoImmersive)"));
        assertTrue(host.contains("private boolean isShortVideoImmersive(int destinationId)"));
        assertTrue(host.contains("ShortVideoLayoutPolicy.useOverlay("));
        assertTrue("edge-to-edge Shorts must not pad the host below the clip",
                host.contains("view.setPadding(0, 0, 0, 0);"));
    }

    @Test
    public void newShortsStringsHaveVietnameseParity() throws Exception {
        for (String key : List.of(
                "short_video_share_label", "short_video_original_label",
                "short_video_like_cd", "short_video_unlike_cd",
                "short_video_feed_tabs", "short_video_tab_following", "short_video_tab_for_you",
                "short_video_empty_following", "short_video_empty_following_action",
                "short_video_rate_limited")) {
            String en = stringValue("values/strings_short_video.xml", key);
            String vi = stringValue("values-vi/strings_short_video.xml", key);
            assertFalse(key + " must be translated", en.isBlank() || vi.isBlank() || en.equals(vi));
        }
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        String target = "@+id/" + id;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (target.equals(node.getAttributeNS(NS_ANDROID, "id"))) {
                return node;
            }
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
