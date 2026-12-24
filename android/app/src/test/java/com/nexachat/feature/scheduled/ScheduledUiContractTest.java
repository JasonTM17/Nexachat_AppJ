package com.nexachat.feature.scheduled;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Layout, copy, and wiring contracts for the restyled schedule sheets. */
public final class ScheduledUiContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void scheduleSendSheetHasPreviewCardPresetsSelectorsAndHint() throws Exception {
        Document sheet = parse("layout/sheet_schedule_send.xml");
        Element card = byId(sheet, "scheduleSendPreviewCard");
        assertEquals("com.google.android.material.card.MaterialCardView", card.getTagName());
        assertEquals("?attr/colorSurfaceContainerLow", card.getAttributeNS(APP, "cardBackgroundColor"));
        assertEquals("@dimen/corner_xl", card.getAttributeNS(APP, "cardCornerRadius"));
        assertEquals("0dp", card.getAttributeNS(APP, "cardElevation"));

        Element label = byId(sheet, "scheduleSendBodyLabel");
        assertEquals("@string/schedule_preview_label", label.getAttributeNS(ANDROID, "text"));
        Element body = byId(sheet, "scheduleSendBody");
        assertEquals("wrap_content", body.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", body.getAttributeNS(ANDROID, "ellipsize"));
        assertEquals("", body.getAttributeNS(ANDROID, "maxLines"));
        assertNotNull(byId(sheet, "scheduleSendToggle"));
        assertNotNull(byId(sheet, "scheduleSendBodyEditLayout"));
        assertNotNull(byId(sheet, "scheduleSendBodyEdit"));

        assertPresetChip(sheet, "schedulePresetTonight", "@string/schedule_preset_tonight");
        assertPresetChip(sheet, "schedulePresetTomorrowMorning",
                "@string/schedule_preset_tomorrow_morning");
        assertPresetChip(sheet, "schedulePresetTomorrowNight",
                "@string/schedule_preset_tomorrow_night");
        assertEquals("HorizontalScrollView",
                childTagContaining(sheet, "scheduleSendPresetScroll"));

        Element date = byId(sheet, "scheduleSendDate");
        assertEquals("com.google.android.material.button.MaterialButton", date.getTagName());
        assertEquals("@dimen/min_touch_target", date.getAttributeNS(ANDROID, "minHeight"));
        assertEquals("@drawable/ic_calendar_today", date.getAttributeNS(APP, "icon"));
        Element time = byId(sheet, "scheduleSendTime");
        assertEquals("@dimen/min_touch_target", time.getAttributeNS(ANDROID, "minHeight"));
        assertEquals("@drawable/ic_schedule_send", time.getAttributeNS(APP, "icon"));

        Element hint = byId(sheet, "scheduleSendHint");
        assertEquals("@string/schedule_send_hint", hint.getAttributeNS(ANDROID, "text"));
        assertEquals("?attr/colorOnSurfaceVariant", hint.getAttributeNS(ANDROID, "textColor"));
        Element error = byId(sheet, "scheduleSendError");
        assertEquals("polite", error.getAttributeNS(ANDROID, "accessibilityLiveRegion"));
        assertEquals("gone", error.getAttributeNS(ANDROID, "visibility"));
        assertEquals("@dimen/min_touch_target",
                byId(sheet, "scheduleSendSubmit").getAttributeNS(ANDROID, "minHeight"));
        assertEquals("@dimen/min_touch_target",
                byId(sheet, "scheduleSendCancel").getAttributeNS(ANDROID, "minHeight"));
        assertNotNull(byId(sheet, "scheduleSendActions"));
    }

    private static void assertPresetChip(Document sheet, String id, String text) {
        Element chip = byId(sheet, id);
        assertEquals("com.google.android.material.chip.Chip", chip.getTagName());
        assertEquals("@style/Widget.NexaChat.Chip.Filter", chip.getAttribute("style"));
        assertEquals(text, chip.getAttributeNS(ANDROID, "text"));
        assertEquals("true", chip.getAttributeNS(ANDROID, "checkable"));
        assertEquals("wrap_content", chip.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", chip.getAttributeNS(ANDROID, "layout_height"));
    }

    @Test
    public void scheduledListSheetHasHintRowAndPreservesStateViews() throws Exception {
        Document sheet = parse("layout/sheet_scheduled_messages.xml");
        Element hint = byId(sheet, "scheduledListHint");
        assertEquals("@string/scheduled_list_hint", hint.getAttributeNS(ANDROID, "text"));
        assertEquals("?attr/colorOnSurfaceVariant", hint.getAttributeNS(ANDROID, "textColor"));
        Element hintRow = byId(sheet, "scheduledListHintRow");
        boolean clockIcon = false;
        NodeList children = hintRow.getElementsByTagName("ImageView");
        for (int i = 0; i < children.getLength(); i++) {
            Element icon = (Element) children.item(i);
            if ("@drawable/ic_schedule_send".equals(icon.getAttributeNS(ANDROID, "src"))) {
                clockIcon = true;
                assertEquals("no", icon.getAttributeNS(ANDROID, "importantForAccessibility"));
            }
        }
        assertTrue("hint row must carry the clock icon", clockIcon);
        assertNotNull(byId(sheet, "scheduledList"));
        assertNotNull(byId(sheet, "scheduledLoading"));
        assertNotNull(byId(sheet, "scheduledEmpty"));
        assertNotNull(byId(sheet, "scheduledError"));
        assertNotNull(byId(sheet, "scheduledListClose"));
    }

    @Test
    public void scheduledItemCardUsesTonalSurfaceClockRowAndStatusPill() throws Exception {
        Document item = parse("layout/item_scheduled_message.xml");
        Element root = item.getDocumentElement();
        assertEquals("com.google.android.material.card.MaterialCardView", root.getTagName());
        assertEquals("?attr/colorSurfaceContainerLow", root.getAttributeNS(APP, "cardBackgroundColor"));
        assertEquals("@dimen/corner_xl", root.getAttributeNS(APP, "cardCornerRadius"));
        assertEquals("0dp", root.getAttributeNS(APP, "cardElevation"));

        Element body = byId(item, "scheduledBody");
        assertEquals("wrap_content", body.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("", body.getAttributeNS(ANDROID, "ellipsize"));
        assertEquals("", body.getAttributeNS(ANDROID, "maxLines"));
        assertNotNull(byId(item, "scheduledToggle"));

        Element timeRow = byId(item, "scheduledTimeRow");
        boolean clockIcon = false;
        NodeList images = timeRow.getElementsByTagName("ImageView");
        for (int i = 0; i < images.getLength(); i++) {
            Element icon = (Element) images.item(i);
            if ("@drawable/ic_schedule_send".equals(icon.getAttributeNS(ANDROID, "src"))) {
                clockIcon = true;
                assertEquals("no", icon.getAttributeNS(ANDROID, "importantForAccessibility"));
            }
        }
        assertTrue("time row must carry the clock icon", clockIcon);
        assertNotNull(byId(item, "scheduledTime"));

        Element status = byId(item, "scheduledStatus");
        assertEquals("wrap_content", status.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@drawable/bg_schedule_status_pill",
                status.getAttributeNS(ANDROID, "background"));
        assertEquals("?attr/textAppearanceLabelMedium",
                status.getAttributeNS(ANDROID, "textAppearance"));
        assertEquals("@dimen/min_touch_target",
                byId(item, "scheduledMenu").getAttributeNS(ANDROID, "layout_width"));
        assertEquals("@dimen/min_touch_target",
                byId(item, "scheduledMenu").getAttributeNS(ANDROID, "layout_height"));
        assertEquals("@string/scheduled_options",
                byId(item, "scheduledMenu").getAttributeNS(ANDROID, "contentDescription"));
    }

    @Test
    public void scheduleStringsExistInBothLocalesWithExpectedCopy() throws Exception {
        Map<String, String> en = parseStrings("values/strings_schedule_ui.xml");
        Map<String, String> vi = parseStrings("values-vi/strings_schedule_ui.xml");
        assertEquals(en.keySet(), vi.keySet());
        Map<String, String> expectedEn = new HashMap<>();
        expectedEn.put("schedule_preview_label", "Scheduled message");
        expectedEn.put("schedule_send_hint",
                "Your message will be sent automatically at the chosen time.");
        expectedEn.put("scheduled_list_hint",
                "Messages are sent automatically at the scheduled time.");
        expectedEn.put("schedule_preset_tonight", "Tonight 20:00");
        expectedEn.put("schedule_preset_tomorrow_morning", "Tomorrow 09:00");
        expectedEn.put("schedule_preset_tomorrow_night", "Tomorrow night 20:00");
        Map<String, String> expectedVi = new HashMap<>();
        expectedVi.put("schedule_preview_label", "Tin nhắn dự kiến");
        expectedVi.put("schedule_send_hint",
                "Tin nhắn sẽ tự động được gửi vào thời điểm đã chọn");
        expectedVi.put("scheduled_list_hint",
                "Tin nhắn sẽ được gửi tự động vào thời điểm đã chọn");
        expectedVi.put("schedule_preset_tonight", "Tối nay 20:00");
        expectedVi.put("schedule_preset_tomorrow_morning", "Ngày mai 09:00");
        expectedVi.put("schedule_preset_tomorrow_night", "Tối mai 20:00");
        assertEquals(expectedEn, en);
        assertEquals(expectedVi, vi);
    }

    @Test
    public void scheduleSendSheetWiresPresetsWithoutLosingExistingFlow() throws Exception {
        String source = source("com/nexachat/feature/scheduled/ui/ScheduleSendSheet.java");
        for (String marker : new String[]{
                "ScheduleTimePresets.timeFor(",
                "ScheduleTimePresets.isAvailable(",
                "ScheduleTimePresets.match(",
                "bindPreset(binding.schedulePresetTonight, ScheduleTimePresets.Preset.TONIGHT_20)",
                "bindPreset(binding.schedulePresetTomorrowMorning,",
                "bindPreset(binding.schedulePresetTomorrowNight,",
                "chip.setEnabled(!scheduling && ScheduleTimePresets.isAvailable(preset, clock, zone))",
                "chip.setChecked(selectedPreset == preset)",
                "binding.scheduleSendBodyLabel.setText(R.string.scheduled_editor_message)",
                "PreviewText.DRAFT.bindExpandable(",
                "STATE_SEND_AT",
                "ImeInsets.applySystemBarBottomPadding(binding.getRoot())",
                "viewModel.schedule(draftBody, selected)",
                "viewModel.edit(editId,",
                "ScheduledMessageText.editorError(error)"}) {
            assertTrue("missing schedule sheet marker: " + marker, source.contains(marker));
        }
        assertFalse("presets must not bypass the shared ViewModel validation",
                source.contains("scheduleDirect("));
    }

    @Test
    public void scheduledListAndAdapterKeepBehaviorWithRestyleMarkers() throws Exception {
        String adapter = source("com/nexachat/feature/scheduled/adapter/ScheduledMessageAdapter.java");
        for (String marker : new String[]{
                "PreviewText.SCHEDULED.bindExpandable(binding.scheduledBody, binding.scheduledToggle, body)",
                "ScheduledMessageText.statusLine(context, message)",
                "ScheduledStatusStyle.toneFor(status)",
                "setBackgroundTintList(",
                "message.isCancelable() ? View.VISIBLE : View.GONE",
                "listener.onMenu(message, binding.scheduledMenu)"}) {
            assertTrue("missing adapter marker: " + marker, adapter.contains(marker));
        }
        String sheet = source("com/nexachat/feature/scheduled/ui/ScheduledMessageListSheet.java");
        for (String marker : new String[]{
                "destructiveLabel(context, R.string.scheduled_action_cancel)",
                "edit.setIcon(R.drawable.ic_edit)",
                "cancel.setIcon(R.drawable.ic_delete)",
                "confirmCancel(message)",
                "openEditor(message)",
                "viewModel.cancelScheduled(message.getId())",
                "binding.scheduledListClose.setOnClickListener(ignored -> dismiss())",
                "ScheduledMessageText.loadError(loadError)",
                "offersRetry(loadError) ? () -> viewModel.retry() : null",
                "applySheetInsets(binding.getRoot())",
                "viewModel.load()"}) {
            assertTrue("missing list sheet marker: " + marker, sheet.contains(marker));
        }
    }

    private static Document parse(String relativeResPath) throws Exception {
        for (String base : new String[]{
                "src/main/res/", "app/src/main/res/", "android/app/src/main/res/",
                "../app/src/main/res/"}) {
            File file = new File(base + relativeResPath);
            if (file.isFile()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(file);
            }
        }
        throw new IllegalStateException("Could not locate " + relativeResPath);
    }

    private static Map<String, String> parseStrings(String relativeResPath) throws Exception {
        Document doc = parse(relativeResPath);
        Map<String, String> values = new HashMap<>();
        NodeList nodes = doc.getDocumentElement().getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            values.put(node.getAttribute("name"), node.getTextContent());
        }
        return values;
    }

    private static String source(String relativeJavaPath) throws Exception {
        for (Path base : new Path[]{
                Path.of("src/main/java"), Path.of("app/src/main/java"),
                Path.of("android/app/src/main/java")}) {
            Path file = base.resolve(relativeJavaPath);
            if (Files.isRegularFile(file)) {
                return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativeJavaPath);
    }

    private static Element byId(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node;
            }
        }
        throw new AssertionError("Missing view id " + id);
    }

    private static String childTagContaining(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (("@+id/" + id).equals(node.getAttributeNS(ANDROID, "id"))) {
                return node.getTagName();
            }
        }
        throw new AssertionError("Missing view id " + id);
    }
}
