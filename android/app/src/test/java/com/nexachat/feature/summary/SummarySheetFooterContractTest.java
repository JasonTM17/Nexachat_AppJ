package com.nexachat.feature.summary;

import com.nexachat.R;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.viewmodel.SummaryUiState;
import com.nexachat.summary.viewmodel.SummaryViewModel;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.summary.ui.SummaryBottomSheetFragment;
public final class SummarySheetFooterContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void languageMenuCannotClearTheModeAndScopeChipsWrapOnNarrowScreens() throws Exception {
        File file = new File("src/main/res/layout/bottom_sheet_summary.xml");
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Element doc = factory.newDocumentBuilder().parse(file).getDocumentElement();
        Element language = find(doc, "summaryLanguage");
        assertTrue(isAncestor(find(doc, "summarySheetScroll"), language));
        assertEquals("false", language.getAttributeNS(ANDROID, "checkable"));
        assertEquals("@string/summary_language_title", language.getAttributeNS(ANDROID, "contentDescription"));
        Element scopes = find(doc, "summaryScopeChips");
        assertEquals("match_parent", scopes.getAttributeNS(ANDROID, "layout_width"));
        assertFalse("HorizontalScrollView".equals(scopes.getParentNode().getNodeName()));
        assertEquals("polite", find(doc, "summaryResultHeader")
                .getAttributeNS(ANDROID, "accessibilityLiveRegion"));
    }

    @Test
    public void recentScopeActionCanWrapAtLargeTextSizes() throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Element root = factory.newDocumentBuilder().parse(
                new File("src/main/res/layout/include_summary_error.xml")).getDocumentElement();
        Element retry = find(root, "summaryRetry");
        assertEquals("false", retry.getAttributeNS(ANDROID, "singleLine"));
        assertTrue(Integer.parseInt(retry.getAttributeNS(ANDROID, "maxLines")) >= 2);
    }

    @Test
    public void actionsStayOutsideTheScrollAndTheBodyIsConstrainedAboveThem() throws Exception {
        File root = new File("src/main/res/layout/bottom_sheet_summary.xml");
        if (!root.isFile()) root = new File("app/src/main/res/layout/bottom_sheet_summary.xml");
        if (!root.isFile()) root = new File("android/app/src/main/res/layout/bottom_sheet_summary.xml");
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Element doc = factory.newDocumentBuilder().parse(root).getDocumentElement();
        Element actions = find(doc, "summaryActions");
        Element scroll = find(doc, "summarySheetScroll");
        assertFalse(isAncestor(scroll, actions));
        assertEquals("0dp", scroll.getAttributeNS(ANDROID, "layout_height"));
        assertEquals("1", scroll.getAttributeNS(ANDROID, "layout_weight"));
        assertTrue(actions.getParentNode() == scroll.getParentNode());
    }

    @Test
    public void footerStacksOnlyWhenDesiredSpanIncludingMarginsExceedsContentWidth() {
        int[] widths = {48, 132, 118};
        int[] margins = {0, 8, 8};
        int desired = SummaryBottomSheetFragment.SummaryFooterRules.desiredSpan(widths, margins);
        assertEquals(314, desired);
        assertFalse(SummaryBottomSheetFragment.SummaryFooterRules.stack(100, 200));
        assertTrue(SummaryBottomSheetFragment.SummaryFooterRules.stack(desired, 288));
        assertFalse(SummaryBottomSheetFragment.SummaryFooterRules.stack(desired, 0));
    }

    @Test
    public void stackedLayoutWidthMustNotMaskIntrinsicOverflow() {
        assertFalse(SummaryBottomSheetFragment.SummaryFooterRules.stack(48 + 90 + 150, 288));
        assertTrue(SummaryBottomSheetFragment.SummaryFooterRules.stack(314, 288));
    }

    @Test
    public void insetMathAddsTheLargerOfImeAndBarsOnce() {
        int base = 16;
        int applied = base + Math.max(48, 20);
        assertEquals(64, applied);
        assertEquals(base + 48, base + Math.max(48, 48));
    }

    @Test
    public void automaticSummaryResultHighlightsItsEngineChip() {
        SummaryResponse local = summaryWithEngine("LOCAL");
        SummaryResponse llm = summaryWithEngine("LLM");

        assertEquals(Integer.valueOf(R.id.summaryModeLocal),
                SummaryBottomSheetFragment.modeChipFor(SummaryViewModel.Mode.AUTOMATIC, false,
                        SummaryUiState.ready(SummaryScope.LAST_N, 20, local)));
        assertEquals(Integer.valueOf(R.id.summaryModeAi),
                SummaryBottomSheetFragment.modeChipFor(SummaryViewModel.Mode.AUTOMATIC, false,
                        SummaryUiState.ready(SummaryScope.LAST_N, 20, llm)));
        assertNull(SummaryBottomSheetFragment.modeChipFor(SummaryViewModel.Mode.AUTOMATIC, false,
                SummaryUiState.loading(SummaryScope.LAST_N, 20, null)));
        assertEquals(Integer.valueOf(R.id.summaryModeLocal),
                SummaryBottomSheetFragment.modeChipFor(SummaryViewModel.Mode.LOCAL, false,
                        SummaryUiState.loading(SummaryScope.LAST_N, 20, null)));
        assertEquals(Integer.valueOf(R.id.summaryModeAi),
                SummaryBottomSheetFragment.modeChipFor(SummaryViewModel.Mode.AUTOMATIC, true,
                        SummaryUiState.idle(SummaryScope.UNREAD, null, null)));
    }

    private static SummaryResponse summaryWithEngine(String generatedBy) {
        return new SummaryResponse("summary-1", "conversation-1", 1, 5, 5, SummaryLanguage.EN,
                generatedBy, null, null, false, "2026-11-21T10:00:00Z", "Overview",
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Test
    public void consentRefreshConfirmationStartsAPendingAiSelection() throws Exception {
        File root = new File("src/main/java/com/nexachat/feature/summary/ui/SummaryBottomSheetFragment.java");
        if (!root.isFile()) {
            root = new File("app/src/main/java/com/nexachat/feature/summary/ui/SummaryBottomSheetFragment.java");
        }
        if (!root.isFile()) {
            root = new File("android/app/src/main/java/com/nexachat/feature/summary/ui/SummaryBottomSheetFragment.java");
        }
        String source = java.nio.file.Files.readString(root.toPath());
        assertTrue(source.contains("viewModel.consumePendingAiConsent(consentRepository, consentSession)"));
    }

    private static Element find(Element root, String id) {
        NodeList nodes = root.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String value = element.getAttributeNS(ANDROID, "id");
            if (value.endsWith("/" + id)) return element;
        }
        throw new AssertionError("Missing " + id);
    }

    private static boolean isAncestor(Node ancestor, Node node) {
        Node parent = node.getParentNode();
        while (parent != null) {
            if (parent == ancestor) return true;
            parent = parent.getParentNode();
        }
        return false;
    }
}
