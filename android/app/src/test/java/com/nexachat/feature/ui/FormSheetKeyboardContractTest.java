package com.nexachat.feature.ui;


import com.nexachat.feature.ui.model.ImeInsets;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Text-entry dialogs outside the host inset padding must move above the keyboard. */
public final class FormSheetKeyboardContractTest {

    @Test
    public void pollAndReminderSheetsResizeAboveTheImeAndAskSheetTracksImeInsets() throws Exception {
        String poll = read("com/nexachat/feature/poll/ui/PollCreateSheet.java");
        String reminder = read("com/nexachat/feature/reminder/ui/ReminderEditorSheet.java");
        for (String sheet : new String[] {poll, reminder}) {
            assertTrue(sheet.contains("extends NexaBottomSheetFragment"));
            assertTrue(sheet.contains("ImeInsets.applySystemBarBottomPadding"));
            assertFalse(sheet.contains("ImeInsets.applyBottomPadding"));
            assertFalse(sheet.contains("applySheetInsets("));
        }
        // The Ask sheet is an expanded chat sheet whose height is owned by the fragment.
        // Under Android 15 edge-to-edge the window is not resized for the IME, so the
        // system-bar-only helper would leave the composer behind the keyboard. It must
        // measure the real window height and pad for max(system bars, IME) instead.
        String ask = read("com/nexachat/feature/ask/ui/AskBottomSheetFragment.java");
        assertTrue(ask.contains("extends NexaBottomSheetFragment"));
        assertTrue(ask.contains("WindowInsetsCompat.Type.ime()"));
        assertTrue(ask.contains("AskSheetViewport.bottomInset("));
        assertTrue(ask.contains("AskSheetViewport.sheetHeight("));
        assertFalse(ask.contains("ImeInsets.applySystemBarBottomPadding"));
        assertFalse(ask.contains("ImeInsets.applyBottomPadding"));
        assertFalse(ask.contains("applySheetInsets("));
        assertFalse("sheet height must not come from full display metrics",
                ask.contains("getDisplayMetrics().heightPixels * 0.9f"));
        String scaffold = read("com/nexachat/feature/ui/ui/NexaBottomSheetFragment.java");
        assertTrue(scaffold.contains("STATE_EXPANDED"));
        assertTrue(scaffold.contains("SOFT_INPUT_ADJUST_RESIZE"));
        assertTrue(scaffold.contains("sheet_max_width"));
    }

    @Test
    public void passwordAndLabelEditorsLiftTheirWindowsAboveTheIme() throws Exception {
        String profile = read("com/nexachat/feature/profile/ui/ProfileFragment.java");
        String labelEditor = read("com/nexachat/feature/label/ui/LabelEditorDialogFragment.java");
        String helper = read("com/nexachat/feature/ui/model/FormDialogs.java");
        assertTrue(profile.contains("FormDialogs.resizeAboveIme"));
        assertTrue(labelEditor.contains("FormDialogs.resizeAboveIme"));
        // All text-entry dialogs route through the shared helper, which is the
        // one place that resizes the window above the IME instead of padding
        // the decor and clipping the title and buttons.
        assertTrue(helper.contains("SOFT_INPUT_ADJUST_RESIZE"));
        assertFalse(labelEditor.contains("ImeInsets.applyToDecor"));
    }

    @Test
    public void forwardPickerResizesAboveTheImeWithSystemBarPadding() throws Exception {
        String forward = read("com/nexachat/feature/chat/ui/ForwardPickerSheet.java");
        assertTrue(forward.contains("extends NexaBottomSheetFragment"));
        assertTrue(forward.contains("ImeInsets.applySystemBarBottomPadding("));
        assertFalse(forward.contains("ImeInsets.applyBottomPadding("));
        assertFalse(forward.contains("applySheetInsets("));
    }

    @Test
    public void everyTextEntryBottomSheetAvoidsDoubleImePadding() throws Exception {
        String[] sheets = {
                "com/nexachat/feature/safety/ui/ReportSheetFragment.java",
                "com/nexachat/feature/scheduled/ui/ScheduleSendSheet.java",
                "com/nexachat/feature/chat/ui/SharedContentSheet.java",
                "com/nexachat/feature/chat/map/ui/LocationPickerDialog.java",
                "com/nexachat/feature/bot/owner/ui/BotCreateBottomSheetFragment.java"
        };
        for (String relative : sheets) {
            String sheet = read(relative);
            assertTrue(relative + " must extend the resizing sheet scaffold",
                    sheet.contains("extends NexaBottomSheetFragment"));
            assertTrue(relative + " must keep system-bar padding for its resizing window",
                    sheet.contains("ImeInsets.applySystemBarBottomPadding("));
            assertFalse(relative + " must not add ime() padding on top of SOFT_INPUT_ADJUST_RESIZE",
                    sheet.contains("applySheetInsets("));
            assertFalse(relative + " must not call applyBottomPadding directly",
                    sheet.contains("ImeInsets.applyBottomPadding("));
        }
    }

    @Test
    public void bottomOffsetUsesTheLargerOfTheBarAndTheKeyboard() {
        assertTrue(ImeInsets.bottomOffset(12, 48, 0) == 60);
        assertTrue(ImeInsets.bottomOffset(12, 48, 320) == 332);
        assertTrue(ImeInsets.bottomOffset(0, 24, 24) == 24);
    }

    private static String read(String relative) throws Exception {
        Path[] candidates = new Path[] {
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
