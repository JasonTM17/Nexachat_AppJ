package com.nexachat.core.database;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
import com.nexachat.core.database.entity.ConversationEntity;
/** Regression coverage for caller-owned wallpaper fields across entity copies. */
public final class ConversationEntityWallpaperUnitTest {

    @Test
    public void renameAndAvatarCopiesPreserveWallpaper() {
        ConversationEntity renamed = row().withTitle("Renamed");
        assertWallpaper("withTitle", renamed);
        assertEquals("Renamed", renamed.getTitle());

        ConversationEntity withAvatar = row().withAvatarUrl("https://cdn.test/group.png");
        assertWallpaper("withAvatarUrl", withAvatar);
        assertEquals("https://cdn.test/group.png", withAvatar.getAvatarUrl());
    }

    @Test
    public void otherStateCopiesPreserveWallpaper() {
        assertWallpaper("withClientColumns",
                row().withClientColumns(15L, "MEMBER", "u-other"));
        assertWallpaper("withPeerDeliveredSeq", row().withPeerDeliveredSeq(12L));
        assertWallpaper("withPinned", row().withPinned(true, 1_500L));
        assertWallpaper("withDisappearingSeconds", row().withDisappearingSeconds(60));
    }

    @Test
    public void wallpaperCopyStillReplacesOnlyWallpaper() {
        ConversationEntity copy = row().withWallpaper("sunset", 55);

        assertEquals("sunset", copy.getWallpaperKey());
        assertEquals(55, copy.getWallpaperDim());
        assertEquals("Group", copy.getTitle());
        assertEquals(10L, copy.getLastMessageSeq());
    }

    private static void assertWallpaper(String copyMethod, ConversationEntity row) {
        assertEquals(copyMethod, "ocean", row.getWallpaperKey());
        assertEquals(copyMethod, 37, row.getWallpaperDim());
    }

    private static ConversationEntity row() {
        return new ConversationEntity(
                "c-1", "GROUP", "Group", 10L, "Hello", "Lan", 1_000L, 3,
                "Lan", null, "https://cdn.test/old.png", 8L, "ADMIN", "u-peer",
                false, 9L, false, null, false, false, false, null,
                "label-1", true, false, "TEXT", 30, 4, true,
                "ocean", 37);
    }
}
