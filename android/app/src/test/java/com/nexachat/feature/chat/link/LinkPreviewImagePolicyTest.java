package com.nexachat.feature.chat.link;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.core.common.AppConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public final class LinkPreviewImagePolicyTest {

    private static final String EXTERNAL_IMAGE = "https://tracker.example/pixel.png";

    @Test
    public void thirdPartyPreviewImageRequiresExplicitTap() {
        assertEquals(LinkPreviewImagePolicy.Mode.TAP_TO_LOAD,
                LinkPreviewImagePolicy.modeFor(EXTERNAL_IMAGE));
        assertEquals("tracker.example", LinkPreviewImagePolicy.hostLabel(EXTERNAL_IMAGE));
    }

    @Test
    public void apiOriginPreviewImageMayLoadAutomatically() {
        String apiImage = AppConfig.API_BASE_URL + "/api/v1/link-preview-images/abc";

        assertEquals(LinkPreviewImagePolicy.Mode.AUTO, LinkPreviewImagePolicy.modeFor(apiImage));
    }

    @Test
    public void unsafeOrMissingPreviewImageIsNone() {
        assertEquals(LinkPreviewImagePolicy.Mode.NONE, LinkPreviewImagePolicy.modeFor(null));
        assertEquals(LinkPreviewImagePolicy.Mode.NONE, LinkPreviewImagePolicy.modeFor(""));
        assertEquals(LinkPreviewImagePolicy.Mode.NONE,
                LinkPreviewImagePolicy.modeFor("javascript:alert(1)"));
        assertEquals(LinkPreviewImagePolicy.Mode.NONE,
                LinkPreviewImagePolicy.modeFor("file:///sdcard/secret.png"));
        assertEquals(LinkPreviewImagePolicy.Mode.NONE,
                LinkPreviewImagePolicy.modeFor("http://127.0.0.1/tracker.png"));
        assertEquals(LinkPreviewImagePolicy.Mode.NONE,
                LinkPreviewImagePolicy.modeFor("https://user:pass@tracker.example/pixel.png"));
    }

    @Test
    public void bindingOnlyIssuesExternalRequestFromTapListener() throws Exception {
        String source = read(
                "src/main/java/com/nexachat/feature/chat/adapter/MessageLinkPreviewBinder.java");
        assertTrue(source.contains("bindLinkPreviewImage(image, imageFrame, loadImage, imageUrl)"));
        assertTrue(source.contains(".diskCacheStrategy(DiskCacheStrategy.NONE)"));
        assertFalse(source.contains("DiskCacheStrategy.AUTOMATIC"));
        int start = source.indexOf("private static void bindLinkPreviewImage(");
        int end = source.indexOf("private static void loadLinkPreviewImage(", start);
        assertTrue(start >= 0 && end > start);
        String binding = source.substring(start, end);

        assertTrue(binding.contains("LinkPreviewImagePolicy.modeFor(imageUrl)"));
        assertTrue(binding.contains("mode == LinkPreviewImagePolicy.Mode.AUTO"));
        assertTrue(binding.contains("loadLinkPreviewImage(image, null, imageUrl)"));
        assertTrue(binding.contains("loadImage.setOnClickListener"));
        assertTrue("no Glide request may be issued before the tap listener",
                !binding.substring(0, binding.indexOf("loadImage.setOnClickListener"))
                        .contains(".load("));
        assertFalse("binding must not directly load the external image",
                binding.contains(".load(imageUrl)"));
    }

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android/app").resolve(source);
        }
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}
