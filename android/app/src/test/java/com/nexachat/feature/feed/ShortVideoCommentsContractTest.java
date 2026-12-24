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
import org.w3c.dom.NodeList;
/** Layout, accessibility, string-parity and wiring contracts for the Shorts comments sheet. */
public final class ShortVideoCommentsContractTest {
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
    public void sheetLayoutProvidesHandleHeaderStatesFooterComposerAndBanner() throws Exception {
        Document doc = parse("layout/sheet_short_video_comments.xml");
        for (String id : List.of(
                "commentsSheetRoot", "commentsTitle", "commentsCount", "commentsClose",
                "commentsList", "commentsLoading", "commentsError", "commentsLoadMoreFooter",
                "commentsLoadMore", "commentsLoadingMoreRow", "commentsLoadingMoreProgress",
                "commentsLoadErrorRow", "commentsLoadErrorText", "commentsLoadRetry",
                "commentsContextBanner", "commentsContextLabel", "commentsContextText",
                "commentsContextCancel", "commentsSendError", "commentsComposer", "commentsInput",
                "commentsSend")) {
            assertNotNull("sheet_short_video_comments.xml missing #" + id, findById(doc, id));
        }
        Element root = findById(doc, "commentsSheetRoot");
        assertEquals("@drawable/bg_short_video_comments_sheet", android(root, "background"));
        assertTrue("sheet must include the shared drag handle", hasHandleInclude(doc));

        Element title = findById(doc, "commentsTitle");
        assertEquals("@string/short_video_comments_title", android(title, "text"));
        Element count = findById(doc, "commentsCount");
        assertEquals("polite", android(count, "accessibilityLiveRegion"));

        Element list = findById(doc, "commentsList");
        assertEquals("androidx.recyclerview.widget.RecyclerView", list.getTagName());
        assertEquals("com.nexachat.core.ui.components.LoadingStateView",
                findById(doc, "commentsLoading").getTagName());
        assertEquals("com.nexachat.core.ui.components.ErrorStateView",
                findById(doc, "commentsError").getTagName());

        Element loadMore = findById(doc, "commentsLoadMore");
        assertEquals("@style/Widget.NexaChat.Button.Text", loadMore.getAttribute("style"));
        assertEquals("@string/short_video_comments_load_more", android(loadMore, "text"));
        assertEquals("@dimen/min_touch_target", android(loadMore, "minHeight"));
        Element progress = findById(doc, "commentsLoadingMoreProgress");
        assertEquals("@string/loading_status", android(progress, "contentDescription"));
        assertEquals("@string/action_retry", android(findById(doc, "commentsLoadRetry"), "text"));
        assertEquals("@dimen/min_touch_target", android(findById(doc, "commentsLoadRetry"), "minHeight"));

        Element input = findById(doc, "commentsInput");
        assertEquals("@string/feed_comment_hint", android(input, "hint"));
        assertEquals("500", android(input, "maxLength"));
        assertTrue(android(input, "inputType").contains("textMultiLine"));
        assertTrue(android(input, "imeOptions").contains("flagNoExtractUi"));
        assertEquals("@dimen/min_touch_target", android(input, "minHeight"));
        assertEquals("@dimen/composer_min_height", android(findById(doc, "commentsComposer"), "minHeight"));
    }

    @Test
    public void sheetSurfacesPersistentInlineSubmitErrorAboveComposer() throws Exception {
        Document doc = parse("layout/sheet_short_video_comments.xml");
        Element error = findById(doc, "commentsSendError");
        assertNotNull(error);
        assertEquals("TextView", error.getTagName());
        assertEquals("match_parent", android(error, "layout_width"));
        assertEquals("wrap_content", android(error, "layout_height"));
        assertEquals("gone", android(error, "visibility"));
        assertEquals("polite", android(error, "accessibilityLiveRegion"));
        assertEquals("@drawable/bg_short_video_comments_banner", android(error, "background"));
        assertEquals("?attr/colorError", android(error, "textColor"));
        assertEquals("@drawable/ic_error_outline", error.getAttributeNS(NS_APP, "drawableStartCompat"));
        assertEquals("?attr/colorError", error.getAttributeNS(NS_APP, "drawableTint"));

        Element root = doc.getDocumentElement();
        NodeList children = root.getChildNodes();
        int errorIndex = -1;
        int composerIndex = -1;
        for (int i = 0; i < children.getLength(); i++) {
            Element child = children.item(i) instanceof Element element ? element : null;
            if (child == null) continue;
            if ("@+id/commentsSendError".equals(child.getAttributeNS(NS_ANDROID, "id"))) {
                errorIndex = i;
            }
            if ("@+id/commentsComposer".equals(child.getAttributeNS(NS_ANDROID, "id"))) {
                composerIndex = i;
            }
        }
        assertTrue("error banner must sit inside the sheet root", errorIndex >= 0);
        assertTrue("error banner must sit immediately above the composer",
                composerIndex > errorIndex);

        String sheet = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoCommentsSheet.java");
        String controller = source(
                "src/main/java/com/nexachat/feature/feed/service/ShortVideoCommentsController.java");
        assertTrue(sheet.contains("binding.commentsSendError.setText("));
        assertTrue(sheet.contains("R.string.feed_comment_failed"));
        assertTrue(sheet.contains("R.string.feed_comment_rate_limited"));
        assertTrue("send failures must switch to the inline banner instead of a hidden snackbar",
                sheet.contains("case COMMENT_FAILED, COMMENT_RATE_LIMITED, NONE -> { }"));
        assertTrue(sheet.contains("renderSubmissionError();"));
        assertTrue("editing the draft clears the inline error",
                sheet.contains("controller.clearSubmissionError();"));
        assertTrue("programmatic text restore must not clear a restored submit error",
                sheet.contains("if (!applyingComposerText)"));
        assertTrue("submit errors survive recreation",
                sheet.contains("STATE_SUBMISSION_ERROR"));
        assertTrue(controller.contains("SubmissionError.FAILED"));
        assertTrue(controller.contains("SubmissionError.RATE_LIMITED"));
    }

    @Test
    public void sheetActionsKeepTouchTargetsAndContentDescriptions() throws Exception {
        Document doc = parse("layout/sheet_short_video_comments.xml");
        for (String id : List.of("commentsClose", "commentsContextCancel", "commentsSend")) {
            Element button = findById(doc, id);
            assertEquals(id + " width", "@dimen/min_touch_target", android(button, "layout_width"));
            assertEquals(id + " height", "@dimen/min_touch_target", android(button, "layout_height"));
            assertTrue(id + " must name its action",
                    android(button, "contentDescription").startsWith("@string/"));
            assertFalse(id + " must not use a borderless circular ripple",
                    android(button, "background").contains("selectableItemBackgroundBorderless"));
        }
        assertEquals("@string/short_video_comments_close_cd",
                android(findById(doc, "commentsClose"), "contentDescription"));
        assertEquals("@string/feed_comment_send",
                android(findById(doc, "commentsSend"), "contentDescription"));
        assertEquals("@string/cd_cancel_edit",
                android(findById(doc, "commentsContextCancel"), "contentDescription"));
        Element contextText = findById(doc, "commentsContextText");
        assertEquals("2", android(contextText, "maxLines"));
    }

    @Test
    public void sheetSurfaceUsesRoundedShortsTokensAndAlwaysDarkTheme() throws Exception {
        Document sheet = parse("drawable/bg_short_video_comments_sheet.xml");
        Element solid = (Element) sheet.getElementsByTagName("solid").item(0);
        assertEquals("@color/nexa_short_video_sheet_surface", android(solid, "color"));
        Element corners = (Element) sheet.getElementsByTagName("corners").item(0);
        assertEquals("@dimen/corner_2xl", android(corners, "topLeftRadius"));
        assertEquals("@dimen/corner_2xl", android(corners, "topRightRadius"));

        Document styles = parse("values/styles_short_video_comments.xml");
        Element theme = style(styles, "ThemeOverlay.NexaChat.ShortVideoComments");
        assertNotNull("dark comments theme must exist", theme);
        assertEquals("Theme.NexaChat.Views", theme.getAttribute("parent"));
        assertEquals("@color/nexa_short_video_sheet_surface", styleItem(theme, "colorSurface"));
        assertEquals("@color/nexa_short_video_sheet_on_surface", styleItem(theme, "colorOnSurface"));
        assertEquals("@color/nexa_short_video_sheet_row", styleItem(theme, "colorSurfaceContainerLow"));
        assertEquals("@color/nexa_short_video_sheet_accent", styleItem(theme, "colorPrimary"));
        assertEquals("@color/nexa_short_video_sheet_on_surface",
                styleItem(theme, "android:textColorPrimary"));
    }

    @Test
    public void sheetStringsHaveEnglishAndVietnameseParity() throws Exception {
        for (String key : List.of(
                "short_video_comments_title", "short_video_comments_close_cd",
                "short_video_comments_load_more", "short_video_comments_loading_more",
                "short_video_comments_load_failed")) {
            String en = stringValue("values/strings_short_video.xml", key);
            String vi = stringValue("values-vi/strings_short_video.xml", key);
            assertFalse(key + " must be translated", en.isBlank() || vi.isBlank() || en.equals(vi));
        }
    }

    @Test
    public void shortsOpensTheInPlaceSheetAndBackClosesItBeforeLeaving() throws Exception {
        String fragment = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("binding.clipCommentButton.setOnClickListener(ignored -> openComments());"));
        assertTrue(fragment.contains("binding.clipCommentCount.setOnClickListener(ignored -> openComments());"));
        int railStart = fragment.indexOf("private void setupRightRailAndScrubber()");
        int railEnd = fragment.indexOf("private void openReactionPeople", railStart);
        String rail = fragment.substring(railStart, railEnd);
        assertFalse("comment rail actions must not navigate to PostDetail", rail.contains("openPostDetail"));
        assertTrue("Original post keeps opening the post detail screen",
                fragment.contains("binding.clipOriginal.setOnClickListener(ignored -> {"));
        assertTrue(fragment.contains("ShortVideoCommentsSheet.newInstance(post.id(), post.commentCount())"));
        assertTrue(fragment.contains(".show(getChildFragmentManager(), ShortVideoCommentsSheet.TAG);"));
        assertTrue(fragment.contains("ShortVideoCommentsPolicy.backAction(commentsShowing())"));
        assertTrue(fragment.contains("ShortVideoCommentsPolicy.BackAction.CLOSE_SHEET"));
        assertTrue(fragment.contains("dismissComments();"));
        assertTrue(fragment.contains("if (!controller.navigateUp()) {"));
        assertTrue(fragment.contains("controller.navigate(R.id.inboxFragment);"));
        assertTrue(fragment.contains("syncBus.observe()"));
        assertTrue(fragment.contains("applyFeedSync"));
        assertTrue(fragment.contains("revealClip(merged);"));
        assertTrue(fragment.contains("syncRequests.clear();"));
    }

    @Test
    public void sheetReusesPostDetailViewModelCommentAdapterAndChildSheets() throws Exception {
        String sheet = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoCommentsSheet.java");
        assertTrue(sheet.contains("new ViewModelProvider(this).get(PostDetailViewModel.class)"));
        assertTrue(sheet.contains("new ShortVideoCommentsController(viewModel, postId, initialCount)"));
        assertTrue(sheet.contains("new CommentAdapter(new CommentAdapter.Listener()"));
        assertTrue(sheet.contains("new CommentsEmptyAdapter("));
        assertTrue(sheet.contains("new ConcatAdapter(commentAdapter, commentsEmptyAdapter)"));
        assertTrue(sheet.contains("viewModel.reactToComment(row, emoji)"));
        assertTrue(sheet.contains("viewModel.loadMoreComments()"));
        assertTrue(sheet.contains("viewModel.retryComments()"));
        assertTrue(sheet.contains("viewModel.deleteComment(comment.id())"));
        assertTrue(sheet.contains("controller.beginEdit(comment, composerText())"));
        assertTrue(sheet.contains("controller.reply(row)"));
        assertTrue(sheet.contains("controller.cancelContext()"));
        assertTrue(sheet.contains("controller.send(composerText())"));
        assertTrue(sheet.contains("AuthorProfileSheetFragment.newInstance("));
        assertTrue(sheet.contains("ReportSheetFragment.forComment(commentId, body)"));
        assertTrue(sheet.contains("public void onReportSent()"));
        assertTrue(sheet.contains("R.string.feed_comment_rate_limited"));
        assertTrue(sheet.contains("R.string.feed_comment_reaction_error"));
        assertTrue(sheet.contains("R.string.feed_report_sent"));
        assertTrue(sheet.contains("public LayoutInflater onGetLayoutInflater("));
        assertTrue(sheet.contains("new ContextThemeWrapper("));
        assertTrue(sheet.contains("R.style.ThemeOverlay_NexaChat_ShortVideoComments"));
        assertTrue(sheet.contains("design_bottom_sheet"));
        assertTrue(sheet.contains("window.setDimAmount(0.55f)"));
        assertTrue(sheet.contains("behavior.setFitToContents(true)"));
        assertTrue(sheet.contains("WindowInsetsCompat.Type.ime()"));
        assertTrue(sheet.contains("ShortVideoCommentsPolicy.heightForBottomInset("));
    }

    @Test
    public void sheetSavesDraftReplyAndEditStateAndReleasesViews() throws Exception {
        String sheet = source("src/main/java/com/nexachat/feature/feed/ui/ShortVideoCommentsSheet.java");
        assertTrue(sheet.contains("public void onSaveInstanceState(@NonNull Bundle outState)"));
        assertTrue(sheet.contains("controller.snapshot()"));
        assertTrue(sheet.contains("controller.restore(new ShortVideoCommentsController.Snapshot("));
        assertTrue(sheet.contains("outState.putString(STATE_DRAFT, composerText());"));
        assertTrue(sheet.contains("binding.commentsInput.removeTextChangedListener(composerWatcher);"));
        assertTrue(sheet.contains("binding.commentsList.clearOnScrollListeners();"));
        assertTrue(sheet.contains("binding.commentsList.setAdapter(null);"));
        assertTrue(sheet.contains("dialogTracker.dismissAll();"));
    }

    private Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new File(resDir, relative));
    }

    private static boolean hasHandleInclude(Document doc) {
        NodeList includes = doc.getElementsByTagName("include");
        for (int i = 0; i < includes.getLength(); i++) {
            Element node = (Element) includes.item(i);
            if ("@layout/include_sheet_handle".equals(node.getAttribute("layout"))) return true;
        }
        return false;
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        String target = "@+id/" + id;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (target.equals(node.getAttributeNS(NS_ANDROID, "id"))) return node;
        }
        return null;
    }

    private static Element style(Document doc, String name) {
        NodeList styles = doc.getElementsByTagName("style");
        for (int i = 0; i < styles.getLength(); i++) {
            Element node = (Element) styles.item(i);
            if (name.equals(node.getAttribute("name"))) return node;
        }
        return null;
    }

    private static String styleItem(Element style, String name) {
        NodeList items = style.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            if (name.equals(item.getAttribute("name"))) return item.getTextContent().trim();
        }
        return "";
    }

    private static String android(Element element, String name) {
        return element.getAttributeNS(NS_ANDROID, name);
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
