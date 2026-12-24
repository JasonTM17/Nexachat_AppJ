package com.nexachat.feature.feed;

import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Source guards for two visual fixes verified against live builds:
 * 1. The feed toolbar notification bell drawable must declare an on-surface tint so it stays visible in light theme.
 * 2. Immersive Reels must stack clipRightRail above clipActions in one column so buttons never overlap on compact viewports.
 */
public final class FeedBellAndReelsRailContractTest {

    @Test
    public void notificationsVectorDeclaresOnSurfaceTintForLightTheme() throws Exception {
        String xml = read("src/main/res/drawable/ic_notifications.xml");
        assertTrue(
                "ic_notifications.xml must specify android:tint=\"?attr/colorOnSurface\"",
                xml.contains("android:tint=\"?attr/colorOnSurface\""));
    }

    @Test
    public void feedBellAndWallpaperVectorsUseOnSurfaceTintInLightTheme() throws Exception {
        for (String name : new String[]{"ic_notifications.xml", "ic_image.xml"}) {
            String xml = read("src/main/res/drawable/" + name);
            assertTrue(name + " must specify android:tint=\"?attr/colorOnSurface\"",
                    xml.contains("android:tint=\"?attr/colorOnSurface\""));
        }
        String menu = read("src/main/res/menu/menu_public_feed.xml");
        assertTrue("the feed wallpaper action must keep using the shared image vector",
                menu.contains("android:icon=\"@drawable/ic_image\""));
    }

    @Test
    public void reelsOverlayStacksEngagementRailAboveShareActions() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        int at = source.indexOf("private void arrangeOverlayActions()");
        assertTrue("arrangeOverlayActions() must exist", at >= 0);
        String body = source.substring(at, Math.min(source.length(), at + 2200));
        int rightRailAdd = body.indexOf("rightColumn.addView(binding.clipRightRail");
        int actionsAdd = body.indexOf("rightColumn.addView(binding.clipActions");
        assertTrue("rightColumn must add clipRightRail above clipActions", rightRailAdd > 0 && actionsAdd > rightRailAdd);
    }

    private static String read(String relative) throws IOException {
        return new String(Files.readAllBytes(Path.of(relative)), StandardCharsets.UTF_8);
    }
}
