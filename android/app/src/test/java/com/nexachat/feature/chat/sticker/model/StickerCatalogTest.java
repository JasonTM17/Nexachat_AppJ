package com.nexachat.feature.chat.sticker.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import com.nexachat.feature.chat.model.SharedContent;
import java.util.HashSet;
import java.util.List;
import org.junit.Test;
/**
 * Pins the sticker wire format and the bundled catalog: every catalog sticker
 * round-trips through {@code nexachat:sticker:v1 <packId>/<stickerId>}, hostile
 * tokens never parse, and the six packs expose 96 unique stickers with asset
 * and cover paths. JVM-only — no Android dependencies.
 */
public final class StickerCatalogTest {

    private static final List<String> EXPECTED_STICKER_IDS = List.of(
            "hi", "love", "haha", "wow", "sad", "cry", "angry", "shy",
            "ok", "yes", "no", "think", "sleep", "party", "thanks", "bye");

    @Test
    public void everyCatalogStickerRoundTripsThroughTheWire() {
        for (StickerPack pack : StickerCatalog.packs()) {
            for (String stickerId : pack.getStickerIds()) {
                SharedContent.Sticker sticker = new SharedContent.Sticker(pack.getId(), stickerId);
                String wire = SharedContent.encode(sticker);
                assertEquals("nexachat:sticker:v1 " + pack.getId() + "/" + stickerId, wire);
                SharedContent.Shared parsed = SharedContent.parse(wire);
                assertTrue(parsed instanceof SharedContent.Sticker);
                assertEquals(sticker, parsed);
                assertEquals(pack.getId(), ((SharedContent.Sticker) parsed).getPackId());
                assertEquals(stickerId, ((SharedContent.Sticker) parsed).getStickerId());
            }
        }
    }

    @Test
    public void unknownPackOrStickerIsRejectedByTheCatalog() {
        assertNull(StickerCatalog.findPack("gc-unknown"));
        assertNull(StickerCatalog.findPack(null));
        assertFalse(StickerCatalog.isKnown("gc-unknown", "hi"));
        assertFalse(StickerCatalog.isKnown("gc-meo-may", "nope"));
        assertFalse(StickerCatalog.isKnown(null, "hi"));
        assertTrue(StickerCatalog.isKnown("gc-meo-may", "hi"));
        // Valid charset is not enough: parse accepts the token, the catalog
        // decides at render time, so findPack stays the authority.
        SharedContent.Shared parsed = SharedContent.parse("nexachat:sticker:v1 gc-unknown/hi");
        assertTrue(parsed instanceof SharedContent.Sticker);
        assertFalse(StickerCatalog.isKnown(
                ((SharedContent.Sticker) parsed).getPackId(),
                ((SharedContent.Sticker) parsed).getStickerId()));
    }

    @Test
    public void malformedStickerTokensDoNotParse() {
        assertNull(SharedContent.parse("nexachat:sticker:v1 GC-MEO-MAY/hi")); // uppercase
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc meo/hi")); // space in pack
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc-meo/h i")); // space in sticker
        assertNull(SharedContent.parse("nexachat:sticker:v1 a/b/c")); // extra slash
        assertNull(SharedContent.parse("nexachat:sticker:v1 /hi")); // empty pack
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc-meo-may/")); // empty sticker
        assertNull(SharedContent.parse("nexachat:sticker:v1gc-meo-may/hi")); // missing space
        assertNull(SharedContent.parse("nexachat:sticker:v1  gc-meo-may/hi")); // double space
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc-meo-may/hi ")); // trailing space
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc-meo-may/hi\nx")); // newline
        assertNull(SharedContent.parse("nexachat:sticker:v1")); // bare prefix
        assertNull(SharedContent.parse("nexachat:sticker:v1 " + "a".repeat(33) + "/hi")); // pack too long
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc-meo-may/" + "a".repeat(33))); // sticker too long
        assertNull(SharedContent.parse("nexachat:sticker:v1 gc_meo_may/hi")); // underscore
        assertNull(SharedContent.parse(null));
    }

    @Test
    public void constructorRejectsInvalidIds() {
        try {
            new SharedContent.Sticker("Bad", "hi");
            fail("uppercase pack id must be rejected");
        } catch (IllegalArgumentException expected) {
        }
        try {
            new SharedContent.Sticker("gc-meo-may", "a/b");
            fail("slash in sticker id must be rejected");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void catalogHasSixPacksWithAtLeastNinetySixStickers() {
        List<StickerPack> packs = StickerCatalog.packs();
        assertEquals(6, packs.size());
        int total = 0;
        for (StickerPack pack : packs) {
            total += pack.getStickerIds().size();
            assertTrue("pack needs a display-name resource", pack.getNameRes() != 0);
        }
        assertTrue("expected at least 96 stickers, got " + total, total >= 96);
        assertEquals(96, total);
    }

    @Test
    public void stickerIdsAreUniquePerPackAndInCatalogOrder() {
        for (StickerPack pack : StickerCatalog.packs()) {
            assertEquals(EXPECTED_STICKER_IDS, pack.getStickerIds());
            assertEquals(pack.getStickerIds().size(),
                    new HashSet<>(pack.getStickerIds()).size());
        }
    }

    @Test
    public void packIdsMatchTheBundledCatalog() {
        List<String> ids = StickerCatalog.packs().stream().map(StickerPack::getId).toList();
        assertEquals(List.of(
                "gc-meo-may", "gc-gau-bong", "gc-cun-con",
                "gc-tho-ngoc", "gc-vit-vang", "gc-capybara"), ids);
    }

    @Test
    public void assetAndCoverPathsAreBuilt() {
        assertEquals("file:///android_asset/stickers/gc-capybara/party.webp",
                StickerCatalog.stickerAssetPath("gc-capybara", "party"));
        assertEquals("file:///android_asset/stickers/gc-capybara/cover.webp",
                StickerCatalog.coverAssetPath("gc-capybara"));
        StickerPack pack = StickerCatalog.findPack("gc-tho-ngoc");
        assertNotNull(pack);
        assertEquals("file:///android_asset/stickers/gc-tho-ngoc/love.webp",
                pack.stickerAssetPath("love"));
        assertEquals("file:///android_asset/stickers/gc-tho-ngoc/cover.webp",
                pack.coverAssetPath());
    }

    @Test
    public void previewAndCopyNeverLeakTheWireToken() {
        SharedContent.Sticker sticker = new SharedContent.Sticker("gc-vit-vang", "wow");
        assertEquals("Sticker", SharedContent.previewText(sticker));
        assertEquals("Sticker", SharedContent.copyText(sticker));
        String wire = SharedContent.encode(sticker);
        assertEquals("Sticker", SharedContent.copyText(wire));
        assertFalse("previews must not use bracketed placeholder text",
                SharedContent.previewText(sticker).contains("["));
    }
}
