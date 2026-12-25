package com.nexachat.feature.invite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.feature.invite.model.InviteHeaderLayoutPolicy;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Invite requests header: one right-aligned row normally (title 0dp weight 1,
 * Refresh button wrap_content), but the fragment must stack the button below
 * the title when large type on a narrow window would squeeze the title below
 * the width of its widest word (the 320dp + 200% letter-wrap regression).
 */
public final class InviteHeaderLayoutPolicyTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";
    // Realistic px stand-ins (dp at density 1) for "PENDING JOIN REQUESTS"
    // (widest word "REQUESTS" + 32dp SectionHeaderView padding) and the
    // "Refresh requests" text button at each font scale.
    private static final int GAP_PX = 8;

    @Test
    public void normalWidthsKeepTitleAndRefreshOnOneRow() {
        assertFalse("411dp at 1.0x keeps one right-aligned row",
                InviteHeaderLayoutPolicy.shouldStack(379, 144, 90, GAP_PX));
        assertFalse("360dp at 1.0x still leaves room for the widest word",
                InviteHeaderLayoutPolicy.shouldStack(328, 144, 90, GAP_PX));
        assertFalse("320dp at 1.0x wraps the title at word boundaries beside the button",
                InviteHeaderLayoutPolicy.shouldStack(288, 144, 90, GAP_PX));
        assertFalse("411dp at 1.3x still fits",
                InviteHeaderLayoutPolicy.shouldStack(379, 187, 117, GAP_PX));
        assertFalse("wide tablet at 200% keeps one row",
                InviteHeaderLayoutPolicy.shouldStack(600, 288, 180, GAP_PX));
    }

    @Test
    public void largeTypeOnNarrowWindowStacksButtonBelowTitle() {
        assertTrue("audited case: 320dp at 200% must stack instead of wrapping per letter",
                InviteHeaderLayoutPolicy.shouldStack(288, 288, 180, GAP_PX));
        assertTrue("320dp at 200% with a slightly narrower button still stacks",
                InviteHeaderLayoutPolicy.shouldStack(288, 250, 160, GAP_PX));
        assertTrue("411dp at 200% stacks",
                InviteHeaderLayoutPolicy.shouldStack(379, 288, 180, GAP_PX));
        assertTrue("320dp at 1.3x stacks",
                InviteHeaderLayoutPolicy.shouldStack(288, 187, 117, GAP_PX));
        assertTrue("narrow row with a long action stacks instead of squeezing the title",
                InviteHeaderLayoutPolicy.shouldStack(288, 260, 160, GAP_PX));
    }

    @Test
    public void unmeasuredViewsDoNotStackPrematurely() {
        assertFalse(InviteHeaderLayoutPolicy.shouldStack(0, 260, 160, GAP_PX));
        assertFalse(InviteHeaderLayoutPolicy.shouldStack(288, 0, 160, GAP_PX));
        assertFalse(InviteHeaderLayoutPolicy.shouldStack(288, 260, 0, GAP_PX));
        assertTrue("negative gap is treated as none, not extra room",
                InviteHeaderLayoutPolicy.shouldStack(300, 150, 160, -50));
        assertFalse("exact fit on one row does not stack",
                InviteHeaderLayoutPolicy.shouldStack(300, 140, 160, -50));
    }

    @Test
    public void layoutKeepsNormalRowAndFragmentStacksAdaptively() throws Exception {
        Document layout = parse("layout/fragment_invite_manage.xml");
        Element row = byId(layout, "requestsHeaderRow");
        assertEquals("LinearLayout", row.getTagName());
        assertEquals("default XML keeps one horizontal row", "horizontal",
                android(row, "orientation"));
        assertEquals("@dimen/space_lg", android(row, "layout_marginTop"));
        Element header = byId(layout, "requestsHeader");
        assertEquals(header.getParentNode(), row);
        assertEquals("0dp", android(header, "layout_width"));
        assertEquals("1", android(header, "layout_weight"));
        Element refresh = byId(layout, "refreshRequestsButton");
        assertEquals(refresh.getParentNode(), row);
        assertEquals("wrap_content", android(refresh, "layout_width"));
        assertEquals("@dimen/min_touch_target", android(refresh, "minHeight"));
        assertEquals("@style/Widget.NexaChat.Button.Text", refresh.getAttribute("style"));

        String headerView = readSource("core/ui/components/SectionHeaderView.java");
        assertTrue("SectionHeaderView exposes widest-word width for adaptive headers",
                headerView.contains("public int minWidthForLongestWord()"));

        String fragment = readSource("feature/invite/ui/InviteManageFragment.java");
        for (String required : List.of(
                "InviteHeaderLayoutPolicy.shouldStack(",
                "binding.requestsHeader.minWidthForLongestWord()",
                "binding.requestsHeaderRow.addOnLayoutChangeListener(headerLayoutListener)",
                "binding.refreshRequestsButton.addOnLayoutChangeListener(headerLayoutListener)",
                "row.setOrientation(LinearLayout.VERTICAL)",
                "row.setOrientation(LinearLayout.HORIZONTAL)",
                "row.setGravity(Gravity.END)",
                "public void onConfigurationChanged(@NonNull Configuration newConfig)")) {
            assertTrue("InviteManageFragment must wire adaptive header: missing " + required,
                    fragment.contains(required));
        }
        int end = fragment.indexOf("private void applyRequestsHeaderLayout()");
        assertTrue(end > 0);
        String method = fragment.substring(end, fragment.indexOf("public void onDestroyView()", end));
        assertTrue("stacked title spans the full row width",
                method.contains("ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT"));
        assertTrue("stacked refresh action keeps wrap width for its 48dp target",
                method.contains("ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT"));
        assertTrue("stacked button sits below the title with a small gap",
                method.contains("buttonParams.topMargin"));
    }

    private static Document parse(String relative) throws Exception {
        for (String base : new String[]{"src/main/res/", "app/src/main/res/", "android/app/src/main/res/"}) {
            File file = new File(base + relative);
            if (file.isFile()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(file);
            }
        }
        throw new AssertionError("Missing res/" + relative);
    }

    private static String readSource(String relativeUnderMainJava) throws Exception {
        for (String base : new String[]{
                "src/main/java/com/nexachat/", "app/src/main/java/com/nexachat/",
                "android/app/src/main/java/com/nexachat/"}) {
            Path candidate = Path.of(base + relativeUnderMainJava);
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing source " + relativeUnderMainJava);
    }

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (("@+id/" + id).equals(element.getAttributeNS(ANDROID, "id"))) return element;
        }
        throw new AssertionError("Missing @" + id);
    }

    private static String android(Element element, String name) {
        return element.getAttributeNS(ANDROID, name);
    }
}
