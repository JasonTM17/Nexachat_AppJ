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
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
/**
 * Source contract for the bounded composer preview: the layout must not rely on drawable-driven
 * {@code adjustViewBounds}/{@code maxHeight} sizing, Glide must be pinned to the policy target,
 * and header dimensions must be read off the main thread without decoding pixels.
 */
public final class ComposePreviewWiringContractTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String NS_APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void composePreviewLayoutHasNoDrawableDrivenSizing() throws Exception {
        Document doc = parse(new File(resDir(), "layout/fragment_post_compose.xml"));
        Element image = findById(doc.getDocumentElement(), "composeImage");
        assertNotNull("composeImage must exist", image);
        assertEquals("match_parent", image.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("wrap_content", image.getAttributeNS(NS_ANDROID, "layout_height"));
        assertEquals("centerCrop", image.getAttributeNS(NS_ANDROID, "scaleType"));
        assertEquals("@drawable/bg_message_image", image.getAttributeNS(NS_ANDROID, "background"));
        assertEquals("@string/feed_post_image_cd",
                image.getAttributeNS(NS_ANDROID, "contentDescription"));
        assertFalse("adjustViewBounds must stay removed so WRAP_CONTENT height cannot fall back "
                + "to Glide's display-length target", image.hasAttributeNS(NS_ANDROID, "adjustViewBounds"));
        assertFalse("maxHeight must stay removed; ComposePreviewSizing owns the 320dp bound",
                image.hasAttributeNS(NS_ANDROID, "maxHeight"));
    }

    @Test
    public void fragmentBoundsGlideToPolicyTargetAndKeepsPreviewAffordances() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/PostComposeFragment.java");

        assertTrue(source.contains("ComposePreviewSizing.maxPreviewHeightPx("));
        assertTrue(source.contains("ComposePreviewSizing.forImage(width, maxHeight, previewSource)"));
        assertTrue(source.contains("params.height = target.viewHeight();"));
        assertTrue(source.contains(".override(target.decodeWidth(), target.decodeHeight())"));
        assertTrue(source.contains("ComposePreviewSizing.downsampleStrategy()"));
        assertFalse("the old unbounded wrap_content load must stay removed",
                source.contains("load(image).centerCrop().into(binding.composeImage)"));

        int applyStart = source.indexOf("private void applyPreviewTarget()");
        int applyEnd = source.indexOf("private int availablePreviewWidthPx()", applyStart);
        assertTrue("applyPreviewTarget must exist", applyStart >= 0 && applyEnd > applyStart);
        String apply = source.substring(applyStart, applyEnd);
        int centerCrop = apply.indexOf(".centerCrop()");
        int downsample = apply.indexOf(".downsample(ComposePreviewSizing.downsampleStrategy())");
        assertTrue("bounded load must keep centerCrop", centerCrop >= 0);
        assertTrue("downsample strategy must be applied after centerCrop() because centerCrop() "
                + "resets Glide's DownsampleStrategy option", downsample > centerCrop);
        assertTrue(apply.contains(".override(target.decodeWidth(), target.decodeHeight())"));

        // Existing preview behaviour and accessibility hooks stay intact.
        assertTrue(source.contains("binding.composeImage.setClipToOutline(true);"));
        assertTrue(source.contains("R.string.feed_compose_photo_position"));
        assertTrue(source.contains("R.string.feed_compose_remove_photo_position"));
        assertTrue(source.contains("binding.composeImage.setContentDescription(getString(R.string.feed_post_image_cd))"));
        assertTrue(source.contains("setOnClickListener(ignored -> advanceImagePreview())"));
        assertTrue(source.contains("setOnClickListener(ignored -> removePreviewedImage())"));
        assertTrue("video thumb keeps its fixed 220dp frame load",
                source.contains(".into(binding.composeVideoThumb)"));
    }

    @Test
    public void composeMediaActionsWrapAllThreeButtonsWithoutHorizontalClipping() throws Exception {
        Document doc = parse(new File(resDir(), "layout/fragment_post_compose.xml"));
        Element actions = findById(doc.getDocumentElement(), "composeMediaActions");
        assertNotNull(actions);
        assertEquals("media actions must wrap instead of scrolling off-screen",
                "androidx.constraintlayout.widget.ConstraintLayout", actions.getTagName());
        assertFalse("no horizontal scroller may hide media actions",
                actions.getElementsByTagName("HorizontalScrollView").getLength() > 0
                        || actions.getElementsByTagName("ScrollView").getLength() > 0);
        assertEquals("match_parent", actions.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("wrap_content", actions.getAttributeNS(NS_ANDROID, "layout_height"));

        String[] ids = {"composeAddImage", "composeAddVideo", "composeAddCamera"};
        String[] strings = {"@string/feed_compose_add_image", "@string/feed_compose_add_video",
                "@string/feed_compose_camera"};
        for (int i = 0; i < ids.length; i++) {
            Element button = findById(actions, ids[i]);
            assertNotNull("missing media action " + ids[i], button);
            assertEquals("com.google.android.material.button.MaterialButton", button.getTagName());
            assertEquals("@style/Widget.NexaChat.Button.Outlined",
                    button.getAttribute("style"));
            assertEquals("buttons must keep their full localized label",
                    strings[i], button.getAttributeNS(NS_ANDROID, "text"));
            assertEquals("wrap_content", button.getAttributeNS(NS_ANDROID, "layout_width"));
            assertEquals("wrap_content", button.getAttributeNS(NS_ANDROID, "layout_height"));
            assertEquals("@dimen/min_touch_target",
                    button.getAttributeNS(NS_ANDROID, "minHeight"));
            assertEquals("labels may wrap to two lines instead of truncating",
                    "2", button.getAttributeNS(NS_ANDROID, "maxLines"));
            assertEquals("center", button.getAttributeNS(NS_ANDROID, "gravity"));
            assertFalse("buttons must not ellipsize their labels",
                    button.hasAttributeNS(NS_ANDROID, "ellipsize"));
        }

        Element flow = findById(actions, "composeMediaActionsFlow");
        assertNotNull("wrapping Flow helper must exist", flow);
        assertEquals("androidx.constraintlayout.helper.widget.Flow", flow.getTagName());
        assertEquals("composeAddImage,composeAddVideo,composeAddCamera",
                flow.getAttributeNS(NS_APP, "constraint_referenced_ids"));
        assertEquals("chain", flow.getAttributeNS(NS_APP, "flow_wrapMode"));
        assertEquals("packed", flow.getAttributeNS(NS_APP, "flow_horizontalStyle"));
        assertEquals("@dimen/space_sm", flow.getAttributeNS(NS_APP, "flow_horizontalGap"));
        assertEquals("@dimen/space_sm", flow.getAttributeNS(NS_APP, "flow_verticalGap"));
        assertEquals("0dp", flow.getAttributeNS(NS_ANDROID, "layout_width"));
        assertEquals("parent", flow.getAttributeNS(NS_APP, "layout_constraintStart_toStartOf"));
        assertEquals("parent", flow.getAttributeNS(NS_APP, "layout_constraintEnd_toEndOf"));
        assertEquals("parent", flow.getAttributeNS(NS_APP, "layout_constraintTop_toTopOf"));
        assertEquals("no", flow.getAttributeNS(NS_ANDROID, "importantForAccessibility"));

        String compose = read("src/main/java/com/nexachat/feature/feed/ui/PostComposeFragment.java");
        assertTrue(compose.contains("binding.composeAddImage.setOnClickListener("));
        assertTrue(compose.contains("binding.composeAddVideo.setOnClickListener("));
        assertTrue(compose.contains("binding.composeAddCamera.setOnClickListener("));
        assertTrue(compose.contains("binding.composeMediaActions.setVisibility(View.GONE)"));
        assertTrue(compose.contains("binding.composeMediaActions.setVisibility(View.VISIBLE)"));
    }

    @Test
    public void glideDownsampleStrategyDelegatesToPureDecodeScale() throws Exception {
        // Glide's DownsampleStrategy cannot be class-loaded in JVM unit tests (Android stubs in
        // its static initializer), so the wiring is pinned here while decodeScale math is
        // covered by ComposePreviewSizingTest.
        String policy = read("src/main/java/com/nexachat/feature/feed/model/ComposePreviewSizing.java");
        assertTrue(policy.contains("private static final class BoundedDownsample extends DownsampleStrategy"));
        assertTrue(policy.contains("return decodeScale(sourceWidth, sourceHeight, requestedWidth, requestedHeight);"));
        assertTrue(policy.contains("return SampleSizeRounding.QUALITY;"));
        assertTrue(policy.contains("return BoundedDownsample.INSTANCE;"));
        assertTrue(policy.contains("public static final int MAX_DECODE_AREA_FACTOR = 2;"));
    }

    @Test
    public void sourceDimensionsAreReadOffMainThreadWithoutPixelDecode() throws Exception {
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/PostComposeFragment.java");
        assertTrue(fragment.contains("Single.fromCallable("));
        assertTrue(fragment.contains(".subscribeOn(Schedulers.io())"));
        assertTrue(fragment.contains(".observeOn(AndroidSchedulers.mainThread())"));
        assertTrue(fragment.contains("ComposePreviewImageSource.read(appContext, image)"));
        assertTrue("stale size reads must be disposable", fragment.contains("previewSizeRead.dispose()"));
        int destroyStart = fragment.indexOf("public void onDestroyView()");
        assertTrue("onDestroyView must exist", destroyStart >= 0);
        assertTrue("view teardown must cancel any in-flight header read",
                fragment.substring(destroyStart).contains("cancelPreviewWork();"));

        String reader = read("src/main/java/com/nexachat/feature/feed/repository/ComposePreviewImageSource.java");
        assertTrue(reader.contains("bounds.inJustDecodeBounds = true;"));
        assertTrue(reader.contains("BitmapFactory.decodeStream(stream, null, bounds);"));
        assertTrue(reader.contains("new ExifInterface(stream)"));
        assertTrue("streams must be closed with try-with-resources",
                reader.contains("try (InputStream stream = open(resolver, uri))"));
        assertTrue("unreadable images must fall back without throwing",
                reader.contains("catch (IOException | RuntimeException"));
        assertFalse("header reader must never decode pixel buffers",
                reader.contains("inJustDecodeBounds = false"));
        assertEquals("exactly one BitmapFactory.decodeStream call (bounds only)",
                1, countOccurrences(reader, "BitmapFactory.decodeStream"));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }

    private static File resDir() {
        File[] candidates = new File[] {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"),
                new File("../app/src/main/res")
        };
        for (File candidate : candidates) {
            if (candidate.isDirectory()
                    && new File(candidate, "layout/fragment_post_compose.xml").isFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[] {
                Path.of(relative),
                Path.of("android/app").resolve(relative),
                Path.of("app").resolve(relative)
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

    private static Element findById(Node node, String idSuffix) {
        if (node.getNodeType() == Node.ELEMENT_NODE) {
            Element element = (Element) node;
            if (("@+id/" + idSuffix).equals(element.getAttributeNS(NS_ANDROID, "id"))) {
                return element;
            }
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Element match = findById(children.item(i), idSuffix);
            if (match != null) {
                return match;
            }
        }
        return null;
    }
}
