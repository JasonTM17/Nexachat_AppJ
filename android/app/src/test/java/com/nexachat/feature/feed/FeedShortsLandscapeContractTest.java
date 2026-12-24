package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
/**
 * Regression contracts for the two B4 landscape runtime layout defects:
 * 1. Feed list collapsed off the landscape viewport because the tall AppBarLayout consumed the
 *    whole page viewport and CoordinatorLayout placed the content below it.
 * 2. Shorts landscape shrank the stage into the strip left above the reappeared dock, with a
 *    stacked toolbar+tabs header leaving ~97dp for the entire clip body.
 */
public final class FeedShortsLandscapeContractTest {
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
            if (candidate.isDirectory() && new File(candidate, "layout/fragment_public_feed.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void landscapeFeedKeepsWeightedListColumnAndScrollableControls() throws Exception {
        Document base = parse("layout/fragment_public_feed.xml");
        Document land = parse("layout-land/fragment_public_feed.xml");

        // Every base id must exist in the landscape variant: the fragment binds them unconditionally.
        List<String> baseIds = new ArrayList<>();
        NodeList baseNodes = base.getElementsByTagName("*");
        for (int i = 0; i < baseNodes.getLength(); i++) {
            Element element = (Element) baseNodes.item(i);
            String id = idName(element);
            if (!id.isEmpty()) baseIds.add(id);
        }
        assertFalse(baseIds.isEmpty());
        for (String id : baseIds) {
            assertNotNull("layout-land/fragment_public_feed.xml missing #" + id, findById(land, id));
        }

        Element list = findById(land, "feedList");
        assertNotNull("feedList missing", list);
        assertEquals("androidx.recyclerview.widget.RecyclerView", list.getTagName());
        assertEquals("match_parent", android(list, "layout_height"));
        assertEquals("match_parent", android(list, "layout_width"));
        assertEquals("false", android(list, "clipToPadding"));
        assertEquals("@dimen/fab_clearance", android(list, "paddingBottom"));

        Element refresh = findById(land, "feedRefresh");
        assertNotNull("feedRefresh missing", refresh);
        assertEquals("androidx.swiperefreshlayout.widget.SwipeRefreshLayout", refresh.getTagName());
        assertEquals("SwipeRefreshLayout wraps the list", refresh, list.getParentNode());

        // The content column is a weighted child of a zero-height row: it can never be pushed
        // off-screen by the toolbar/header regardless of viewport height or font scale.
        Element contentColumn = (Element) refresh.getParentNode();
        assertEquals("FrameLayout", contentColumn.getTagName());
        assertEquals("0dp", android(contentColumn, "layout_width"));
        assertEquals("match_parent", android(contentColumn, "layout_height"));
        assertEquals("1", android(contentColumn, "layout_weight"));
        assertFalse("landscape content must not rely on CoordinatorLayout appbar scrolling",
                "appbar_scrolling_view_behavior".equals(appAttr(contentColumn, "layout_behavior")));

        Element row = (Element) contentColumn.getParentNode();
        assertEquals("LinearLayout", row.getTagName());
        assertEquals("horizontal", android(row, "orientation"));
        assertEquals("0dp", android(row, "layout_height"));
        assertEquals("1", android(row, "layout_weight"));
        Element column = (Element) row.getParentNode();
        assertEquals("LinearLayout", column.getTagName());
        assertEquals("vertical", android(column, "orientation"));
        assertEquals("match_parent", android(column, "layout_height"));
        assertEquals("match_parent", android(column, "layout_width"));

        // Controls (search, keyword feedback, chips, notes) live in a bounded, vertically
        // scrollable side pane so they stay reachable without stealing list height.
        Element controlsScroll = ancestorByTag(findById(land, "feedSearchCard"), "ScrollView");
        assertNotNull("search card must live in the scrollable controls pane", controlsScroll);
        assertEquals("match_parent", android(controlsScroll, "layout_height"));
        assertEquals("true", android(controlsScroll, "fillViewport"));
        assertFalse("controls pane must be bounded, not match_parent width",
                "match_parent".equals(android(controlsScroll, "layout_width")));
        assertEquals("controls pane sits beside the content column", controlsScroll,
                previousElementSibling(contentColumn));
        for (String id : new String[] {"feedSearchCard", "feedKeywordEmpty",
                "feedAuthorFilterRow", "feedNotes"}) {
            Element control = findById(land, id);
            assertNotNull(id + " missing", control);
            assertEquals(id + " must be inside the controls ScrollView",
                    controlsScroll, ancestorByTag(control, "ScrollView"));
        }

        // Toolbar stays pinned above the split row, inside feedAppBar (setExpanded remains safe).
        Element appBar = findById(land, "feedAppBar");
        assertNotNull("feedAppBar missing", appBar);
        assertEquals("com.google.android.material.appbar.AppBarLayout", appBar.getTagName());
        assertNotNull(findById(land, "feedToolbar"));
        assertEquals("toolbar stays inside the AppBarLayout", appBar,
                ancestorByTag(findById(land, "feedToolbar"), "com.google.android.material.appbar.AppBarLayout"));
        assertFalse("feedList must not be an AppBarLayout child",
                ancestorByTag(list, "com.google.android.material.appbar.AppBarLayout") != null);
        assertFalse("landscape layout must not use appbar_scrolling_view_behavior",
                read("layout-land/fragment_public_feed.xml").contains("appbar_scrolling_view_behavior"));

        // Loading / empty / error states fill the same weighted content column.
        for (String id : new String[] {"feedLoading", "feedEmpty", "feedError"}) {
            Element state = findById(land, id);
            assertNotNull(id + " missing", state);
            assertEquals(id + " must be a direct child of the content column",
                    contentColumn, state.getParentNode());
            assertEquals("match_parent", android(state, "layout_height"));
            assertEquals("match_parent", android(state, "layout_width"));
        }
        Element loadMore = findById(land, "feedLoadMoreProgress");
        assertNotNull(loadMore);
        assertEquals(contentColumn, loadMore.getParentNode());

        // FAB and wallpaper stay on the shared root.
        Element compose = findById(land, "feedCompose");
        assertEquals("bottom|end", android(compose, "layout_gravity"));
        assertNotNull(findById(land, "feedWallpaper"));

        // Portrait keeps the collapsing CoordinatorLayout + AppBarLayout header.
        String portraitXml = read("layout/fragment_public_feed.xml");
        assertTrue("portrait feed must keep its collapsing app bar",
                portraitXml.contains("@string/appbar_scrolling_view_behavior"));
    }

    @Test
    public void landscapeFeedListHeightMathSurvivesShortViewportsAndLargeFonts() throws Exception {
        // B4 emulator: 900x1875 @ 420dpi -> landscape pageViewport 605px = 230dp once dock is shown.
        // Only the toolbar is outside the weighted row: 64dp minHeight -> list column >= 166dp
        // at 1.0x, and the toolbar grows while the weighted row keeps every remaining pixel.
        int viewportDp = Math.round(605f / (420f / 160f));
        Document dimens = parseDimens();
        int toolbarMinDp = dimenDp(dimens, "app_bar_min_height");
        assertTrue("toolbar min height should be 64dp", toolbarMinDp > 0 && toolbarMinDp <= 64);
        int listColumnDp = viewportDp - toolbarMinDp;
        assertTrue("landscape feed list column must stay positive on the 605px B4 viewport, was "
                + listColumnDp + "dp", listColumnDp >= 120);

        // Large fonts grow the 64dp toolbar, not the weighted list column's guaranteed remainder.
        Document land = parse("layout-land/fragment_public_feed.xml");
        Element contentColumn = (Element) findById(land, "feedRefresh").getParentNode();
        Element row = (Element) contentColumn.getParentNode();
        assertEquals("0dp", android(row, "layout_height"));
        assertEquals("1", android(row, "layout_weight"));
    }

    @Test
    public void errorStateScrollsSoRetryStaysReachableInShortLandscapeColumn() throws Exception {
        String source = readJava("com/nexachat/core/ui/components/ErrorStateView.java");
        assertTrue("error state must scroll when its content is taller than the viewport",
                source.contains("NestedScrollView"));
        assertTrue(source.contains("scroll.setFillViewport(true);"));
        assertTrue(source.contains("R.layout.view_error_state"));
        assertTrue(source.contains("R.id.retryButton"));
        Document land = parse("layout-land/fragment_public_feed.xml");
        assertEquals("match_parent", android(findById(land, "feedError"), "layout_height"));
    }

    @Test
    public void landscapeRotationRecreatesHostSoShortsRearrangesFromScratch() throws Exception {
        String manifest = readProjectFile("AndroidManifest.xml");
        Matcher activity = Pattern.compile(
                "<activity[^>]*android:name=\"\\.core\\.ui\\.activity\\.NexaHostActivity\"[^>]*>",
                Pattern.DOTALL).matcher(manifest);
        assertTrue("NexaHostActivity must exist in the manifest", activity.find());
        assertFalse("NexaHostActivity must recreate on rotation so layout-land and arrangeBody rerun",
                activity.group().contains("configChanges"));
        String fragment = readJava("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String created = methodBody(fragment, "public void onViewCreated(");
        assertTrue("Shorts must arrange its body on every recreated view",
                created.contains("arrangeBody();"));
        int arrangeAt = created.indexOf("arrangeBody();");
        int setupPagerAt = created.indexOf("setupReelsPager();");
        assertTrue("body must be arranged before the pager is set up",
                arrangeAt > 0 && setupPagerAt > arrangeAt);
    }

    @Test
    public void shortsLandscapeUsesInlineHeaderSplitBodyAndVisibleToolbarBack() throws Exception {
        String fragment = readJava("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String arrange = methodBody(fragment, "private void arrangeBody()");
        assertTrue("landscape must keep the dock-hidden overlay decision separate",
                arrange.contains("ShortVideoLayoutPolicy.useOverlay("));
        assertTrue("landscape places the feed tabs inline before building the split body",
                arrange.contains("ShortVideoLayoutPolicy.inlineLandscapeHeader("));
        int inlineAt = arrange.indexOf("arrangeOverlayHeaderTabs();");
        int splitAt = arrange.indexOf("arrangeLandscapeSplitBody();");
        assertTrue("inline header must be arranged before the split body",
                inlineAt > 0 && splitAt > inlineAt);
        assertTrue("landscape split body remains the non-large-text landscape layout",
                arrange.contains("if (landscape && !largeText && !(shortWindow && narrow))"));
        assertTrue("large-text / compact fallback keeps the scrollable body",
                arrange.contains("arrangeScrollableBody(config.screenHeightDp, largeText);"));

        String created = methodBody(fragment, "public void onViewCreated(");
        assertTrue("Shorts computes whether the host dock is hidden",
                created.contains("ShortVideoLayoutPolicy.hidesDock("));
        assertTrue("Shorts shows a toolbar back control whenever the dock is hidden",
                created.contains("R.id.shortVideoFragment, openedViaDeepLink, hidesDock"));
        assertTrue(created.contains("binding.clipToolbar.setNavigationOnClickListener(ignored -> leaveShorts());"));

        String host = readJava("com/nexachat/core/ui/activity/NexaHostActivity.java");
        String immersive = methodBody(host, "private boolean isShortVideoImmersive(int destinationId)");
        assertTrue("host dock policy hides the dock for landscape Shorts too",
                immersive.contains("ShortVideoLayoutPolicy.hidesDock("));
        String bars = methodBody(host, "private void updateShortVideoBars(View host, boolean enabled)");
        assertTrue("portrait overlay stays the only edge-to-edge Shorts layout",
                bars.contains("ShortVideoLayoutPolicy.useOverlay("));
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }

    private Document parseDimens() throws Exception {
        return parse("values/dimens_nexachat.xml");
    }

    private static int dimenDp(Document dimens, String name) {
        NodeList nodes = dimens.getElementsByTagName("dimen");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (name.equals(node.getAttribute("name"))) {
                String raw = node.getTextContent().trim();
                assertTrue("expected dp dimen for " + name + ", was " + raw, raw.endsWith("dp"));
                return Integer.parseInt(raw.substring(0, raw.length() - 2));
            }
        }
        throw new AssertionError("Missing dimen " + name);
    }

    private String read(String relativeRes) throws Exception {
        return Files.readString(new File(resDir, relativeRes).toPath(), StandardCharsets.UTF_8);
    }

    private String readJava(String relativeToMainJava) throws Exception {
        return Files.readString(new File(mainDir(), "java/" + relativeToMainJava).toPath(),
                StandardCharsets.UTF_8);
    }

    private String readProjectFile(String relativeToMain) throws Exception {
        return Files.readString(new File(mainDir(), relativeToMain).toPath(),
                StandardCharsets.UTF_8);
    }

    private File mainDir() {
        return resDir.getParentFile();
    }

    private static String android(Element element, String name) {
        return element.getAttributeNS(NS_ANDROID, name);
    }

    private static String appAttr(Element element, String name) {
        return element.getAttributeNS(NS_APP, name);
    }

    private static String idName(Element element) {
        String id = android(element, "id");
        return id.startsWith("@+id/") ? id.substring(5) : "";
    }

    private static Element findById(Document doc, String target) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (target.equals(idName(node))) return node;
        }
        return null;
    }

    private static Element ancestorByTag(Element element, String tagName) {
        if (element == null) return null;
        Node parent = element.getParentNode();
        while (parent instanceof Element parentElement) {
            if (tagName.equals(parentElement.getTagName())) return parentElement;
            parent = parent.getParentNode();
        }
        return null;
    }

    private static Element previousElementSibling(Element element) {
        Node node = element.getPreviousSibling();
        while (node != null && node.getNodeType() != Node.ELEMENT_NODE) {
            node = node.getPreviousSibling();
        }
        return (Element) node;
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
}
