package com.nexachat.res;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Guards the large-font / narrow-dialog layout fixes from the UI deep polish sweep:
 * bot-owner metadata rows and the token receipt actions must wrap instead of
 * clipping, and the webhook secret editor must expose an accessible label.
 */
public final class UiDeepPolishLayoutContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void botOwnerRowWrapsMetadataInsteadOfSqueezingUsername() throws Exception {
        Document doc = parse("layout/item_bot_owner.xml");
        Element root = doc.getDocumentElement();
        assertEquals("androidx.constraintlayout.widget.ConstraintLayout", root.getTagName());

        Element name = findById(doc, "botOwnerItemName");
        assertNotNull(name);
        assertEquals("0dp", attr(name, "layout_width"));
        assertEquals("parent", appAttr(name, "layout_constraintStart_toStartOf"));
        assertEquals("parent", appAttr(name, "layout_constraintEnd_toEndOf"));

        List<String> ids = List.of(
                "botOwnerItemUsername", "botOwnerItemTokenStatus", "botOwnerItemDeliveryMode");
        Element flow = flowReferencing(doc, ids);
        assertNotNull("metadata must live in a wrapping Flow", flow);
        assertEquals("packed", appAttr(flow, "flow_horizontalStyle"));
        assertEquals("chain", appAttr(flow, "flow_wrapMode"));
        assertEquals("0", appAttr(flow, "flow_horizontalBias"));
        assertEquals("@id/botOwnerItemName", appAttr(flow, "layout_constraintTop_toBottomOf"));

        for (String id : ids) {
            Element view = findById(doc, id);
            assertNotNull(id, view);
            assertEquals("wrap_content", attr(view, "layout_width"));
            assertFalse(id + " must not truncate to a single ellipsized line", "1".equals(attr(view, "maxLines")));
            assertFalse(id + " must not ellipsize", "end".equals(attr(view, "ellipsize")));
            assertEquals("Flow children must be direct siblings", flow.getParentNode(), view.getParentNode());
        }
    }

    @Test
    public void tokenReceiptActionsWrapEndAlignedInsteadOfClipping() throws Exception {
        Document doc = parse("layout/dialog_bot_token.xml");
        Element actions = findById(doc, "botTokenActions");
        assertNotNull("token dialog must expose the actions container", actions);
        assertEquals("androidx.constraintlayout.widget.ConstraintLayout", actions.getTagName());

        List<String> ids = List.of("botTokenCopyButton", "botTokenCloseButton");
        Element flow = flowReferencing(doc, ids);
        assertNotNull("copy/close buttons must live in a wrapping Flow", flow);
        assertEquals("packed", appAttr(flow, "flow_horizontalStyle"));
        assertEquals("chain", appAttr(flow, "flow_wrapMode"));
        assertEquals("1", appAttr(flow, "flow_horizontalBias"));
        assertEquals(actions, flow.getParentNode());

        for (String id : ids) {
            Element button = findById(doc, id);
            assertNotNull(id, button);
            assertEquals("wrap_content", attr(button, "layout_width"));
            assertEquals("wrap_content", attr(button, "layout_height"));
            assertEquals("2", attr(button, "maxLines"));
            assertEquals("true", appAttr(button, "layout_constrainedWidth"));
            assertEquals("@dimen/min_touch_target", attr(button, "minHeight"));
            assertEquals("", attr(button, "layout_weight"));
            assertEquals(actions, button.getParentNode());
        }
    }

    @Test
    public void webhookSecretEditorHasAccessibleLabelInBothLocales() throws Exception {
        Document delivery = parse("layout/view_bot_owner_delivery.xml");
        Element layout = findById(delivery, "botDeliverySecretLayout");
        assertNotNull(layout);
        assertEquals("@string/bot_delivery_secret_label", attr(layout, "hint"));

        Element input = findById(delivery, "botDeliverySecretInput");
        assertNotNull(input);
        assertEquals("", attr(input, "autofillHints"));
        assertEquals("noExcludeDescendants", attr(input, "importantForAutofill"));

        Document en = parse("values/strings.xml");
        Document vi = parse("values-vi/strings.xml");
        String enLabel = stringValue(en, "bot_delivery_secret_label");
        String viLabel = stringValue(vi, "bot_delivery_secret_label");
        assertEquals("Webhook secret", enLabel);
        assertFalse("VI label must be translated", viLabel.isEmpty());
        assertFalse("VI label must not be identical to EN", viLabel.equals(enLabel));
    }

    private static Element flowReferencing(Document doc, List<String> ids) {
        NodeList flows = doc.getElementsByTagName("androidx.constraintlayout.helper.widget.Flow");
        for (int i = 0; i < flows.getLength(); i++) {
            Element flow = (Element) flows.item(i);
            String[] referenced = appAttr(flow, "constraint_referenced_ids").split(",");
            List<String> names = new ArrayList<>();
            for (String ref : referenced) {
                names.add(ref.trim());
            }
            if (names.containsAll(ids)) {
                return flow;
            }
        }
        return null;
    }

    private static String stringValue(Document doc, String name) {
        NodeList strings = doc.getElementsByTagName("string");
        for (int i = 0; i < strings.getLength(); i++) {
            Element el = (Element) strings.item(i);
            if (name.equals(el.getAttribute("name"))) {
                return el.getTextContent().trim();
            }
        }
        return "";
    }

    private static Document parse(String relative) throws Exception {
        File file = new File(locateRes(), relative);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static File locateRes() {
        for (String path : List.of("src/main/res", "app/src/main/res", "android/app/src/main/res")) {
            File dir = new File(path);
            if (dir.isDirectory()) return dir;
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            String value = el.getAttributeNS(ANDROID, "id");
            if (("@+id/" + id).equals(value) || ("@id/" + id).equals(value)) {
                return el;
            }
        }
        return null;
    }

    private static String attr(Element el, String name) {
        String value = el.getAttributeNS(ANDROID, name);
        return value.isEmpty() ? el.getAttribute("android:" + name) : value;
    }

    private static String appAttr(Element el, String name) {
        String value = el.getAttributeNS(APP, name);
        if (value.isEmpty()) value = el.getAttributeNS(ANDROID, name);
        return value.isEmpty() ? el.getAttribute("app:" + name) : value;
    }
}
