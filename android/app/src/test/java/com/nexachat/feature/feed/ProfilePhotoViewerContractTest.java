package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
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
 * Wiring and layout contracts for the Android profile photo viewer: the
 * author sheet opens it only for photos that resolve, and the fullscreen
 * dialog provides dark chrome, close/back/swipe dismiss, paging between
 * cover and avatar, captions and loading/error/retry fallbacks.
 */
public final class ProfilePhotoViewerContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    private static final String[] VIEWER_STRINGS = {
            "cd_profile_photo_close",
            "cd_profile_photo_cover",
            "cd_profile_photo_avatar",
            "cd_profile_photo_cover_named",
            "cd_profile_photo_avatar_named",
            "profile_photo_kind_cover",
            "profile_photo_kind_avatar",
            "profile_photo_load_error",
            "profile_photo_image_cd"
    };

    @Test
    public void authorSheetOpensViewerOnlyWhenPhotoResolves() throws Exception {
        String sheet = read("src/main/java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        assertTrue("header render rebinds photo taps after avatar updates",
                sheet.contains("currentAvatarUrl = avatarUrl;"));
        assertTrue(sheet.contains("bindPhotoViewerTaps();"));
        assertTrue("cover url is captured from the loaded profile",
                sheet.contains("currentCoverUrl = profile.coverUrl();"));
        assertTrue(sheet.contains("ProfilePhotoViewerRules.canOpen("));
        assertTrue(sheet.contains("path -> AppConfig.absoluteMediaUrl(path)"));

        String taps = between(sheet, "private void bindPhotoViewerTaps()",
                "private String photoActionDescription(");
        int coverBranch = taps.indexOf("if (hasCover)");
        int avatarBranch = taps.indexOf("if (hasAvatar)");
        assertTrue(coverBranch >= 0 && avatarBranch > coverBranch);
        String coverBlock = taps.substring(coverBranch, avatarBranch);
        int coverElseAt = coverBlock.indexOf("} else {");
        assertTrue(coverElseAt > 0);
        String coverIf = coverBlock.substring(0, coverElseAt);
        String coverElse = coverBlock.substring(coverElseAt);
        assertTrue(coverIf.contains("binding.authorCover.setClickable(true)"));
        assertTrue(coverIf.contains("openPhotoViewer(ProfilePhotoViewerRules.PhotoKind.COVER)"));
        assertTrue(coverIf.contains("photoActionDescription(ProfilePhotoViewerRules.PhotoKind.COVER)"));
        assertTrue("missing cover clears the listener instead of opening an empty viewer",
                coverElse.contains("binding.authorCover.setOnClickListener(null);"));
        assertTrue(coverElse.contains("binding.authorCover.setClickable(false)"));

        String avatarBlock = taps.substring(avatarBranch);
        int avatarElseAt = avatarBlock.indexOf("} else {");
        assertTrue(avatarElseAt > 0);
        String avatarIf = avatarBlock.substring(0, avatarElseAt);
        String avatarElse = avatarBlock.substring(avatarElseAt);
        assertTrue(avatarIf.contains("binding.authorProfileAvatar.setClickable(true)"));
        assertTrue(avatarIf.contains("openPhotoViewer(ProfilePhotoViewerRules.PhotoKind.AVATAR)"));
        assertTrue(avatarIf.contains("IMPORTANT_FOR_ACCESSIBILITY_YES"));
        assertTrue("missing avatar clears the listener instead of opening an empty viewer",
                avatarElse.contains("binding.authorProfileAvatar.setOnClickListener(null);"));
        assertTrue(avatarElse.contains("binding.authorProfileAvatar.setClickable(false)"));
        assertTrue(avatarElse.contains("IMPORTANT_FOR_ACCESSIBILITY_NO"));

        String action = between(sheet, "private String photoActionDescription(",
                "private void openPhotoViewer(");
        for (String key : new String[]{
                "R.string.cd_profile_photo_cover", "R.string.cd_profile_photo_avatar",
                "R.string.cd_profile_photo_cover_named", "R.string.cd_profile_photo_avatar_named"}) {
            assertTrue("missing accessible description key " + key, action.contains(key));
        }

        String open = between(sheet, "private void openPhotoViewer(",
                "private void openChat()");
        assertTrue(open.contains("ProfilePhotoViewerRules.buildGallery("));
        assertTrue(open.contains("ProfilePhotoViewerRules.startIndex(gallery, tapped)"));
        assertTrue("no-op when the tapped photo is unavailable", open.contains("if (startIndex < 0)"));
        assertTrue("never show over a saved state", open.contains("manager.isStateSaved()"));
        assertTrue("only one viewer dialog at a time",
                open.contains("manager.findFragmentByTag(ProfilePhotoViewerDialogFragment.TAG) != null"));
        assertTrue(open.contains("ProfilePhotoViewerDialogFragment.newInstance(resolvedName, gallery, startIndex)"));
        assertTrue(open.contains(".show(manager, ProfilePhotoViewerDialogFragment.TAG)"));
    }

    @Test
    public void sheetCoverAndAvatarKeepAccessibleTouchTargets() throws Exception {
        Document sheet = parse("layout/sheet_author_profile.xml");
        Element cover = element(sheet, "authorCover");
        assertEquals("com.nexachat.core.ui.components.ProfileCoverView", cover.getTagName());
        assertEquals("@string/profile_cover", cover.getAttributeNS(ANDROID, "contentDescription"));
        Element avatar = element(sheet, "authorProfileAvatar");
        assertEquals("com.nexachat.core.ui.components.AvatarView", avatar.getTagName());
        String avatarSize = avatar.getAttributeNS(ANDROID, "layout_width");
        assertTrue(avatarSize.startsWith("@dimen/"));
        String dimenName = avatarSize.substring("@dimen/".length());
        Document dimens = parse("values/dimens_nexachat.xml");
        NodeList all = dimens.getElementsByTagName("dimen");
        boolean found = false;
        for (int i = 0; i < all.getLength(); i++) {
            Element dimen = (Element) all.item(i);
            if (dimenName.equals(dimen.getAttribute("name"))) {
                found = true;
                assertTrue("avatar tap target must stay >= 48dp", dp(dimen.getTextContent().trim()) >= 48);
            }
        }
        assertTrue("avatar size dimen must resolve", found);
    }

    @Test
    public void viewerDialogIsFullscreenDarkZoomableAndDismissible() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/ProfilePhotoViewerDialogFragment.java");
        assertTrue(source.contains("extends DialogFragment"));
        assertTrue(source.contains("R.style.Theme_NexaChat_ProfilePhotoViewer"));
        assertTrue(source.contains("dialog.setCanceledOnTouchOutside(false)"));
        assertTrue(source.contains("window.setStatusBarColor(backdrop)"));
        assertTrue(source.contains("window.setNavigationBarColor(backdrop)"));
        assertTrue("Back press dismisses the cancelable dialog", !source.contains("setCancelable(false)"));
        assertTrue(source.contains("ui.profilePhotoClose.setOnClickListener(v -> dismissAllowingStateLoss())"));
        assertTrue("swipe-down dismiss from the shared zoomable view",
                source.contains("image.setOnDismiss("));
        assertTrue(source.contains("ZoomableMediaImageView image = page.profilePhotoImage"));
        assertTrue("authenticated media URLs load via Glide like the media viewer",
                source.contains("Glide.with(ProfilePhotoViewerDialogFragment.this)"));
        assertTrue(source.contains(".load(photo.getUrl())"));
        assertTrue(source.contains("DiskCacheStrategy.AUTOMATIC"));
        assertTrue(source.contains(".fitCenter()"));
        assertTrue(source.contains("onLoadFailed("));
        assertTrue(source.contains("onResourceReady("));
        assertTrue(source.contains("loadState.fail(generation)"));
        assertTrue(source.contains("loadState.succeed(generation)"));
        assertTrue(source.contains("page.profilePhotoProgress.setVisibility(View.VISIBLE)"));
        assertTrue(source.contains("page.profilePhotoError.setVisibility(View.VISIBLE)"));
        assertTrue(source.contains("page.profilePhotoRetry.setOnClickListener(v -> retryLoad())"));
        assertTrue(source.contains("loadState.canRetry()"));
        assertTrue("single-photo galleries disable paging", source.contains("setUserInputEnabled(false)"));
        assertTrue(source.contains("ui.profilePhotoPager.setCurrentItem(startIndex, false)"));
        assertTrue(source.contains("registerOnPageChangeCallback(pageChangeCallback)"));
        assertTrue(source.contains("unregisterOnPageChangeCallback(pageChangeCallback)"));
        assertTrue(source.contains("updateChrome(position)"));
        assertTrue(source.contains("R.string.profile_photo_kind_cover"));
        assertTrue(source.contains("R.string.profile_photo_kind_avatar"));
        assertTrue(source.contains("R.string.profile_photo_image_cd"));
    }

    @Test
    public void viewerDialogLayoutsMeetA11yTouchAndFallbackContracts() throws Exception {
        Document dialog = parse("layout/dialog_profile_photo_viewer.xml");
        Element root = dialog.getDocumentElement();
        assertEquals("@color/nexa_media_meta_surface", root.getAttributeNS(ANDROID, "background"));
        assertEquals("androidx.viewpager2.widget.ViewPager2",
                element(dialog, "profilePhotoPager").getTagName());
        Element close = element(dialog, "profilePhotoClose");
        assertEquals("ImageButton", close.getTagName());
        assertTrue("close touch target width >= 48dp", dp(close.getAttributeNS(ANDROID, "layout_width")) >= 48);
        assertTrue("close touch target height >= 48dp", dp(close.getAttributeNS(ANDROID, "layout_height")) >= 48);
        assertEquals("@string/cd_profile_photo_close", close.getAttributeNS(ANDROID, "contentDescription"));
        assertEquals("@drawable/ic_close", close.getAttributeNS(ANDROID, "src"));
        Element caption = element(dialog, "profilePhotoCaption");
        assertEquals("wrap_content", caption.getAttributeNS(ANDROID, "layout_height"));
        assertFalse(caption.hasAttributeNS(ANDROID, "maxLines"));
        Element kind = element(dialog, "profilePhotoKind");
        assertEquals("wrap_content", kind.getAttributeNS(ANDROID, "layout_height"));
        Element counter = element(dialog, "profilePhotoCounter");
        assertEquals("gone", counter.getAttributeNS(ANDROID, "visibility"));

        Document page = parse("layout/item_profile_photo_page.xml");
        Element image = element(page, "profilePhotoImage");
        assertEquals("com.nexachat.feature.media.ui.ZoomableMediaImageView", image.getTagName());
        assertEquals("@string/cd_media_photo_zoom", image.getAttributeNS(ANDROID, "contentDescription"));
        Element progress = element(page, "profilePhotoProgress");
        assertEquals("@string/loading_status", progress.getAttributeNS(ANDROID, "contentDescription"));
        Element error = element(page, "profilePhotoError");
        assertEquals("gone", error.getAttributeNS(ANDROID, "visibility"));
        Element errorMessage = element(page, "profilePhotoErrorMessage");
        assertEquals("@string/profile_photo_load_error", errorMessage.getAttributeNS(ANDROID, "text"));
        assertEquals("wrap_content", errorMessage.getAttributeNS(ANDROID, "layout_height"));
        assertFalse(errorMessage.hasAttributeNS(ANDROID, "maxLines"));
        Element retry = element(page, "profilePhotoRetry");
        assertEquals("@string/action_retry", retry.getAttributeNS(ANDROID, "text"));
        assertTrue("retry button keeps 48dp touch target",
                dp(retry.getAttributeNS(ANDROID, "minHeight")) >= 48);
    }

    @Test
    public void viewerAppliesSystemBarInsetsToChromeKeepingPagerFullBleed() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/ProfilePhotoViewerDialogFragment.java");
        assertTrue("edge-to-edge on every API level so the inset listener owns the padding",
                source.contains("WindowCompat.setDecorFitsSystemWindows(window, false)"));
        assertTrue("cutout content may extend into the short edges",
                source.contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES"));
        assertTrue(source.contains("ViewCompat.setOnApplyWindowInsetsListener(root,"));
        assertTrue(source.contains("WindowInsetsCompat.Type.systemBars()"));
        assertTrue(source.contains("WindowInsetsCompat.Type.displayCutout()"));
        assertTrue("base margin is captured before the listener so repeated dispatches do not compound",
                source.contains("final int baseCloseTop = closeParams.topMargin;"));
        assertTrue(source.contains("ProfilePhotoViewerInsetsPolicy.offset(baseCloseTop, bars.top)"));
        assertTrue(source.contains("ui.profilePhotoBottomBar.setPadding("));
        assertTrue(source.contains("ViewCompat.requestApplyInsets(root);"));
        assertFalse("the fullscreen pager must stay unpadded behind the system bars",
                source.contains("profilePhotoPager.setPadding"));
        assertFalse("the root must not be padded or the pager would shrink out of the bar area",
                source.contains("root.setPadding"));

        String layout = read("src/main/res/layout/dialog_profile_photo_viewer.xml");
        assertTrue("close button remains a top-end 48dp target",
                layout.contains("android:layout_gravity=\"top|end\""));
        assertTrue("the bottom caption bar sits at the bottom and is padded at runtime",
                layout.contains("android:id=\"@+id/profilePhotoBottomBar\"")
                        && layout.contains("android:layout_gravity=\"bottom\""));
    }

    @Test
    public void viewerStyleAndStringsExistInBothLocales() throws Exception {
        String styles = read("src/main/res/values/styles_profile_viewer.xml");
        assertTrue(styles.contains("name=\"Theme.NexaChat.ProfilePhotoViewer\""));
        assertTrue(styles.contains("parent=\"Theme.Material3.Dark.NoActionBar\""));
        assertTrue(styles.contains("name=\"android:windowIsFloating\">false<"));
        assertTrue(styles.contains("@color/nexa_media_meta_surface"));

        String en = read("src/main/res/values/strings_profile_viewer.xml");
        String vi = read("src/main/res/values-vi/strings_profile_viewer.xml");
        for (String key : VIEWER_STRINGS) {
            assertTrue(key + " missing from values/strings_profile_viewer.xml",
                    en.contains("name=\"" + key + "\""));
            assertTrue(key + " missing from values-vi/strings_profile_viewer.xml",
                    vi.contains("name=\"" + key + "\""));
        }
        assertTrue(en.contains("name=\"cd_profile_photo_close\">Close photo<"));
        assertTrue(vi.contains("name=\"cd_profile_photo_close\">Đóng ảnh<"));
        assertTrue(en.contains("name=\"profile_photo_kind_cover\">Cover photo<"));
        assertTrue(vi.contains("name=\"profile_photo_kind_cover\">Ảnh bìa<"));
        assertTrue(en.contains("name=\"profile_photo_kind_avatar\">Profile photo<"));
        assertTrue(vi.contains("name=\"profile_photo_kind_avatar\">Ảnh đại diện<"));
        assertTrue(vi.contains("name=\"profile_photo_load_error\">Không thể tải ảnh này<"));
        assertTrue(en.contains("%1$s") && vi.contains("%1$s"));
    }

    private static double dp(String value) throws Exception {
        assertNotNull(value);
        if (value.startsWith("@dimen/")) {
            String name = value.substring("@dimen/".length());
            Document dimens = parse("values/dimens_nexachat.xml");
            NodeList nodes = dimens.getElementsByTagName("dimen");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element dimen = (Element) nodes.item(i);
                if (name.equals(dimen.getAttribute("name"))) {
                    return dp(dimen.getTextContent().trim());
                }
            }
            throw new AssertionError("Unknown dimen " + value);
        }
        assertTrue("expected dp value, was " + value, value.endsWith("dp"));
        return Double.parseDouble(value.substring(0, value.length() - 2));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("missing marker: " + start, from >= 0);
        if (to < 0) {
            return source.substring(from);
        }
        return source.substring(from, to);
    }

    private static Document parse(String relativeResPath) throws Exception {
        for (String candidate : new String[]{
                "src/main/res/", "app/src/main/res/", "android/app/src/main/res/", "../app/src/main/res/"}) {
            File file = new File(candidate + relativeResPath);
            if (file.isFile()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(file);
            }
        }
        throw new IllegalStateException("Could not locate " + relativeResPath);
    }

    private static Element element(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing view id " + id);
    }

    private static String read(String relativePath) throws Exception {
        for (String candidate : new String[]{
                "", "app/", "android/app/", "../app/"}) {
            File file = new File(candidate + relativePath);
            if (file.isFile()) {
                return new String(Files.readAllBytes(Path.of(file.getPath())), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
