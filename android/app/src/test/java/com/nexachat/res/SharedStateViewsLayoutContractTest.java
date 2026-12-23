package com.nexachat.res;

import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Shared loading/empty/error views must inflate their v2 templates and expose polite live regions.
 */
public final class SharedStateViewsLayoutContractTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String NS_APP = "http://schemas.android.com/apk/res-auto";

    private File resDir;
    private File javaDir;

    @Before
    public void setUp() {
        File[] resCandidates = new File[] {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"),
                new File("../app/src/main/res")
        };
        for (File candidate : resCandidates) {
            if (candidate.isDirectory() && new File(candidate, "values/colors_nexachat.xml").isFile()) {
                resDir = candidate;
                javaDir = new File(candidate.getParentFile().getParentFile(), "java");
                if (!javaDir.isDirectory()) {
                    javaDir = new File("android/app/src/main/java");
                }
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    @Test
    public void statusTextViewsDeclarePoliteLiveRegion() throws Exception {
        Map<String, String> layoutToStatusId = new LinkedHashMap<>();
        layoutToStatusId.put("view_loading_state.xml", "loadingLabel");
        layoutToStatusId.put("view_empty_state.xml", "emptyMessage");
        layoutToStatusId.put("view_error_state.xml", "errorMessage");

        for (Map.Entry<String, String> entry : layoutToStatusId.entrySet()) {
            Document doc = parse(new File(resDir, "layout/" + entry.getKey()));
            Element status = findElementById(doc.getDocumentElement(), entry.getValue());
            assertNotNull(entry.getKey() + " must declare @" + entry.getValue(), status);
            assertEquals(entry.getKey() + " @" + entry.getValue()
                            + " must use android:accessibilityLiveRegion=\"polite\"",
                    "polite", status.getAttributeNS(NS_ANDROID, "accessibilityLiveRegion"));
        }
    }

    @Test
    public void loadingSpinnerIsNamedAndOptionalLabelStaysHiddenByDefault() throws Exception {
        Document layout = parse(new File(resDir, "layout/view_loading_state.xml"));
        Element spinner = findElementById(layout.getDocumentElement(), "loadingSpinner");
        assertNotNull(spinner);
        assertEquals("@string/loading_status", spinner.getAttributeNS(NS_ANDROID, "contentDescription"));
        Element label = findElementById(layout.getDocumentElement(), "loadingLabel");
        assertNotNull(label);
        assertEquals("polite", label.getAttributeNS(NS_ANDROID, "accessibilityLiveRegion"));
        assertEquals("gone", label.getAttributeNS(NS_ANDROID, "visibility"));

        Document english = parse(new File(resDir, "values/strings.xml"));
        Document vietnamese = parse(new File(resDir, "values-vi/strings.xml"));
        assertEquals("Loading", findString(english, "loading_status").getTextContent().trim());
        assertEquals("Đang tải", findString(vietnamese, "loading_status").getTextContent().trim());
    }

    @Test
    public void iconsAreDecorativeAndRetryIsNamed() throws Exception {
        Document emptyDoc = parse(new File(resDir, "layout/view_empty_state.xml"));
        Element emptyIcon = findElementById(emptyDoc.getDocumentElement(), "emptyIcon");
        assertNotNull(emptyIcon);
        assertEquals("no", emptyIcon.getAttributeNS(NS_ANDROID, "importantForAccessibility"));

        Document errorDoc = parse(new File(resDir, "layout/view_error_state.xml"));
        Element errorIcon = findElementById(errorDoc.getDocumentElement(), "errorIcon");
        assertNotNull(errorIcon);
        assertEquals("no", errorIcon.getAttributeNS(NS_ANDROID, "importantForAccessibility"));

        Element retryButton = findElementById(errorDoc.getDocumentElement(), "retryButton");
        assertNotNull(retryButton);
        assertEquals("@string/action_retry", retryButton.getAttributeNS(NS_ANDROID, "text"));
    }

    @Test
    public void emptyStateScrollsWhenContentOutgrowsViewport() throws Exception {
        Document doc = parse(new File(resDir, "layout/view_empty_state.xml"));
        Element root = doc.getDocumentElement();
        assertEquals("large-font empty states must remain reachable in short viewports",
                "androidx.core.widget.NestedScrollView", root.getTagName());
        assertEquals("the centered content should fill tall viewports",
                "true", root.getAttributeNS(NS_ANDROID, "fillViewport"));

        Element column = null;
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE) {
                column = (Element) children.item(i);
                break;
            }
        }
        assertNotNull("empty state content column", column);
        assertEquals("LinearLayout", column.getTagName());
        assertEquals("vertical", column.getAttributeNS(NS_ANDROID, "orientation"));
        assertEquals("center", column.getAttributeNS(NS_ANDROID, "gravity"));
        assertEquals("wrap_content", column.getAttributeNS(NS_ANDROID, "layout_height"));

        for (String id : new String[] {"emptyTitle", "emptyMessage", "emptyAction"}) {
            assertNotNull("scroll container must still expose #" + id,
                    findElementById(root, id));
        }
    }

    @Test
    public void emptyIconStaysHiddenUntilAnIconIsSet() throws Exception {
        Document doc = parse(new File(resDir, "layout/view_empty_state.xml"));
        Element icon = findElementById(doc.getDocumentElement(), "emptyIcon");
        assertNotNull(icon);
        assertEquals("message-only states must not reserve icon space",
                "gone", icon.getAttributeNS(NS_ANDROID, "visibility"));
    }

    @Test
    public void emptyIconKeepsItsOwnDrawablePalette() throws Exception {
        Document doc = parse(new File(resDir, "layout/view_empty_state.xml"));
        Element icon = findElementById(doc.getDocumentElement(), "emptyIcon");
        assertNotNull(icon);
        assertEquals("a layout-level tint flattens multi-colour empty art",
                "", icon.getAttributeNS(NS_APP, "tint"));
        assertEquals("", icon.getAttributeNS(NS_ANDROID, "tint"));

        Document chat = parse(new File(resDir, "drawable/ic_empty_chat.xml"));
        NodeList paths = chat.getElementsByTagName("path");
        assertTrue("empty-state art must contain paths", paths.getLength() > 0);
        for (int i = 0; i < paths.getLength(); i++) {
            String fill = ((Element) paths.item(i)).getAttributeNS(NS_ANDROID, "fillColor");
            assertTrue("empty-state art must use named palette colors, not raw hex: " + fill,
                    fill.startsWith("@color/") || fill.startsWith("?attr/"));
        }
    }

    @Test
    public void singleColourEmptyGlyphsAreTintedInCode() throws Exception {
        File source = new File(resDir.getParentFile(),
                "java/com/nexachat/core/ui/components/EmptyStateView.java");
        String text = new String(java.nio.file.Files.readAllBytes(source.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        int start = text.indexOf("public void setIcon(");
        assertTrue("setIcon must exist", start >= 0);
        String body = text.substring(start, text.indexOf('}', text.indexOf("setVisibility", start)));
        assertTrue("white single-colour glyphs must be tinted, or they vanish on the surface",
                body.contains("setImageTintList"));
        assertTrue("only the multi-colour illustration may skip the tint",
                body.contains("R.drawable.ic_empty_chat"));
    }

    @Test
    public void stateIconsAndIndicatorUseTheSharedSizes() throws Exception {
        Document emptyDoc = parse(new File(resDir, "layout/view_empty_state.xml"));
        Element emptyIcon = findElementById(emptyDoc.getDocumentElement(), "emptyIcon");
        Document errorDoc = parse(new File(resDir, "layout/view_error_state.xml"));
        Element errorIcon = findElementById(errorDoc.getDocumentElement(), "errorIcon");
        for (Element icon : new Element[] {emptyIcon, errorIcon}) {
            assertNotNull(icon);
            assertEquals("@dimen/state_icon_size",
                    icon.getAttributeNS(NS_ANDROID, "layout_width"));
            assertEquals("@dimen/state_icon_size",
                    icon.getAttributeNS(NS_ANDROID, "layout_height"));
        }

        Document loadingDoc = parse(new File(resDir, "layout/view_loading_state.xml"));
        Element spinner = findElementById(loadingDoc.getDocumentElement(), "loadingSpinner");
        assertNotNull(spinner);
        assertEquals("@dimen/loading_indicator_size",
                spinner.getAttributeNS(NS_APP, "indicatorSize"));
    }

    @Test
    public void viewClassesInflateTheirTemplates() throws Exception {
        assertInflates("LoadingStateView.java", "R.layout.view_loading_state", "R.id.loadingLabel");
        assertInflates("EmptyStateView.java", "R.layout.view_empty_state", "R.id.emptyMessage");
        assertInflates("EmptyStateView.java", "R.layout.view_empty_state", "R.id.emptyTitle");
        assertInflates("ErrorStateView.java", "R.layout.view_error_state", "R.id.errorMessage");
    }

    @Test
    public void emptyStateExposesCompactModeForTightCollapsingHeaders() throws Exception {
        Document doc = parse(new File(resDir, "layout/view_empty_state.xml"));
        Element column = findElementById(doc.getDocumentElement(), "emptyContentColumn");
        assertNotNull("view_empty_state.xml must expose #emptyContentColumn", column);
        String source = readJava("EmptyStateView.java");
        assertTrue("EmptyStateView must expose setCompact(boolean)",
                source.contains("public void setCompact(boolean compact)"));
        assertTrue("EmptyStateView must toggle #emptyContentColumn gravity in compact mode",
                source.contains("R.id.emptyContentColumn") && source.contains("Gravity.TOP"));
    }

    private void assertInflates(String classFile, String layoutRef, String idRef) throws Exception {
        String source = readJava(classFile);
        assertTrue(classFile + " must inflate " + layoutRef, source.contains(layoutRef));
        assertTrue(classFile + " must bind " + idRef, source.contains(idRef));
    }

    private String readJava(String name) throws Exception {
        File direct = new File(javaDir, "com/nexachat/core/ui/components/" + name);
        if (direct.isFile()) {
            return new String(Files.readAllBytes(direct.toPath()), StandardCharsets.UTF_8);
        }
        File[] candidates = new File[] {
                new File("src/main/java/com/nexachat/core/ui/components/" + name),
                new File("app/src/main/java/com/nexachat/core/ui/components/" + name),
                new File("android/app/src/main/java/com/nexachat/core/ui/components/" + name)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing " + name);
    }

    private static Element findElementById(Node node, String idSuffix) {
        if (node.getNodeType() == Node.ELEMENT_NODE) {
            Element el = (Element) node;
            String id = el.getAttributeNS(NS_ANDROID, "id");
            if (id != null && id.endsWith("/" + idSuffix)) {
                return el;
            }
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Element match = findElementById(children.item(i), idSuffix);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static Element findString(Document document, String name) {
        NodeList strings = document.getDocumentElement().getElementsByTagName("string");
        for (int i = 0; i < strings.getLength(); i++) {
            Element value = (Element) strings.item(i);
            if (name.equals(value.getAttribute("name"))) return value;
        }
        throw new AssertionError("Missing string " + name);
    }

    private static Document parse(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }
}
