package com.nexachat.feature.chat;

import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/**
 * Album cells and sticker tiles are sibling targets with identical content, so
 * their TalkBack names must carry a position (or another distinguishing token)
 * instead of repeating one shared label for every cell.
 */
public final class ChatMediaA11yContractTest {

    @Test
    public void albumCellsAnnounceTheirPositionInTheGrid() throws Exception {
        String binder = readSource("feature/chat/adapter/MessageBubbleBinder.java");
        assertTrue("each album cell receives its 1-based position and the total",
                binder.contains("bindAlbumCell(cell0, message, attachments.get(0), 1, total)"));
        assertTrue(binder.contains("bindAlbumCell(cell1, message, attachments.get(1), 2, total)"));
        assertTrue(binder.contains("bindAlbumCell(cell2, message, attachments.get(2), 3, total)"));
        assertTrue(binder.contains("bindAlbumCell(cell3, message, attachments.get(3), 4, total)"));
        assertTrue("the cell label is the positional attachment string",
                binder.contains("R.string.cd_open_attachment_position, position, total"));
    }

    @Test
    public void stickerTilesAnnounceTheirPositionInThePack() throws Exception {
        String adapter = readSource("feature/chat/sticker/adapter/StickerAdapter.java");
        assertTrue("sticker tiles must not repeat the pack name alone",
                adapter.contains("R.string.sticker_grid_content_description"));
        assertTrue("the adapter must pass the 1-based tile position and the pack size",
                adapter.contains("position + 1"));
    }

    @Test
    public void bothNewStringsExistInBothLocales() throws Exception {
        assertTrue(read("src/main/res/values/strings_chat.xml")
                .contains("<string name=\"cd_open_attachment_position\">"));
        assertTrue(read("src/main/res/values-vi/strings_chat.xml")
                .contains("<string name=\"cd_open_attachment_position\">"));
        assertTrue(read("src/main/res/values/strings_stickers.xml")
                .contains("<string name=\"sticker_grid_content_description\">"));
        assertTrue(read("src/main/res/values-vi/strings_stickers.xml")
                .contains("<string name=\"sticker_grid_content_description\">"));
    }

    private static String readSource(String relativePath) throws Exception {
        return read("src/main/java/com/nexachat/" + relativePath);
    }

    private static String read(String relativePath) throws Exception {
        File[] candidates = new File[]{
                new File(relativePath),
                new File("app/" + relativePath),
                new File("android/app/" + relativePath),
                new File("../app/" + relativePath)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
