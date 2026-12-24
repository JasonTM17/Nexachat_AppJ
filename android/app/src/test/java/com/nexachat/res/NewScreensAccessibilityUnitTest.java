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
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
/**
 * Audit tests verifying accessibility and localization invariants on new auth and profile screens:
 * - Dynamic error banners have accessibilityLiveRegion="polite"
 * - High-contrast text colors on themed destructive buttons
 * - Password input icon consistency
 * - Vietnamese string polish for auth and settings
 */
public final class NewScreensAccessibilityUnitTest {

    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String NS_APP = "http://schemas.android.com/apk/res-auto";

    private File resDir;

    @Before
    public void setUp() {
        File[] candidates = new File[] {
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"),
                new File("../app/src/main/res")
        };
        for (File candidate : candidates) {
            if (candidate.isDirectory() && new File(candidate, "values/colors_nexachat.xml").isFile()) {
                resDir = candidate;
                return;
            }
        }
        throw new IllegalStateException("Could not locate res directory");
    }

    private Document loadXml(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(file);
    }

    private Element findElementById(Node node, String idSuffix) {
        if (node.getNodeType() == Node.ELEMENT_NODE) {
            Element el = (Element) node;
            String id = el.getAttributeNS(NS_ANDROID, "id");
            if (id == null || id.isEmpty()) {
                id = el.getAttribute("android:id");
            }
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

    private String getAttr(Element el, String ns, String localName) {
        String val = el.getAttributeNS(ns, localName);
        if (val == null || val.isEmpty()) {
            val = el.getAttribute(localName);
        }
        return val == null ? "" : val;
    }

    @Test
    public void errorBannersHaveAccessibilityLiveRegion() throws Exception {
        Map<String, String> layoutToErrorId = new HashMap<>();
        layoutToErrorId.put("fragment_login.xml", "errorBanner");
        layoutToErrorId.put("fragment_register.xml", "errorBanner");
        layoutToErrorId.put("fragment_profile.xml", "profileError");
        layoutToErrorId.put("fragment_recovery_email_form.xml", "recoveryFormError");
        layoutToErrorId.put("fragment_recovery_email_manage.xml", "recoveryEmailError");
        layoutToErrorId.put("fragment_recovery_email_otp.xml", "recoveryOtpError");
        layoutToErrorId.put("fragment_chat.xml", "chatError");

        for (Map.Entry<String, String> entry : layoutToErrorId.entrySet()) {
            File layoutFile = new File(resDir, "layout/" + entry.getKey());
            Document doc = loadXml(layoutFile);
            Element el = findElementById(doc.getDocumentElement(), entry.getValue());
            assertNotNull(entry.getKey() + " must contain @" + entry.getValue(), el);
            String liveRegion = getAttr(el, NS_ANDROID, "accessibilityLiveRegion");
            assertEquals(entry.getKey() + " error banner @" + entry.getValue()
                    + " must declare android:accessibilityLiveRegion=\"polite\"", "polite", liveRegion);
        }

        File landscapeChat = new File(resDir, "layout-land/fragment_chat.xml");
        Element landscapeError = findElementById(
                loadXml(landscapeChat).getDocumentElement(), "chatError");
        assertNotNull("landscape fragment_chat.xml must contain @chatError", landscapeError);
        assertEquals("landscape chat error must use a polite live region", "polite",
                getAttr(landscapeError, NS_ANDROID, "accessibilityLiveRegion"));
    }

    @Test
    public void newMessageSendActionAnnouncesSendingOnce() throws Exception {
        File chatFragment = new File(resDir.getParentFile(),
                "java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue("ChatFragment.java must exist", chatFragment.isFile());
        String chat = new String(Files.readAllBytes(chatFragment.toPath()), StandardCharsets.UTF_8);
        assertTrue(chat.contains("composer.bind();"));
        File composer = new File(resDir.getParentFile(),
                "java/com/nexachat/feature/chat/model/ChatComposer.java");
        String source = new String(Files.readAllBytes(composer.toPath()), StandardCharsets.UTF_8);
        int handlerStart = source.indexOf("binding.composerBar.sendButton.setOnClickListener");
        int handlerEnd = source.indexOf(
                "binding.composerBar.messageInput.setOnEditorActionListener", handlerStart);
        assertTrue("send button handler must be present", handlerStart >= 0 && handlerEnd > handlerStart);
        String handler = source.substring(handlerStart, handlerEnd);
        int editBranchStart = handler.indexOf("if (viewModel.isEditing())");
        int sendBranchStart = handler.indexOf("} else {", editBranchStart);
        assertTrue("new-message send branch must be present",
                editBranchStart >= 0 && sendBranchStart > editBranchStart);
        String sendBranch = handler.substring(sendBranchStart, handler.length())
                .replaceAll("\\s+", "");
        assertEquals("send branch must announce once", 1,
                countOccurrences(sendBranch, "announceForAccessibility("));
        assertTrue("send branch must announce the sending state",
                sendBranch.contains("binding.composerBar.sendButton.announceForAccessibility("
                        + "fragment.getString(R.string.cd_sending));"));
    }

    private int countOccurrences(String source, String needle) {
        int count = 0;
        int from = 0;
        while ((from = source.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    @Test
    public void deleteAccountConfirmButtonHasOnErrorTextColor() throws Exception {
        File file = new File(resDir, "layout/fragment_delete_account.xml");
        Document doc = loadXml(file);
        Element button = findElementById(doc.getDocumentElement(), "confirmDelete");
        assertNotNull("fragment_delete_account.xml must contain confirmDelete", button);
        String textColor = getAttr(button, NS_ANDROID, "textColor");
        assertEquals("confirmDelete must declare android:textColor=\"?attr/colorOnError\"",
                "?attr/colorOnError", textColor);
    }

    @Test
    public void deleteAccountPasswordLayoutHasVisibilityIcon() throws Exception {
        File file = new File(resDir, "layout/fragment_delete_account.xml");
        Document doc = loadXml(file);
        Element layout = findElementById(doc.getDocumentElement(), "passwordLayout");
        assertNotNull("fragment_delete_account.xml must contain passwordLayout", layout);
        String endIcon = getAttr(layout, NS_APP, "endIconDrawable");
        assertEquals("passwordLayout must declare app:endIconDrawable=\"@drawable/ic_visibility\"",
                "@drawable/ic_visibility", endIcon);
    }

    @Test
    public void languageChoicesScrollWithoutMovingTheToolbar() throws Exception {
        Document doc = loadXml(new File(resDir, "layout/fragment_language_settings.xml"));
        Element root = doc.getDocumentElement();
        Element scroll = findElementById(root, "languageScroll");
        assertNotNull("language choices need a scroll container", scroll);
        assertEquals("androidx.core.widget.NestedScrollView", scroll.getTagName());
        assertNotNull("the options must be reachable inside the scroller",
                findElementById(scroll, "languageOptions"));
        Element toolbar = findElementById(root, "languageToolbar");
        assertNotNull(toolbar);
        assertEquals(root, toolbar.getParentNode());
    }

    @Test
    public void vietnameseStringsPolishedForNewScreens() throws Exception {
        File viStringsFile = new File(resDir, "values-vi/strings.xml");
        Document doc = loadXml(viStringsFile);
        Map<String, String> map = new HashMap<>();
        NodeList nodes = doc.getDocumentElement().getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            map.put(el.getAttribute("name"), el.getTextContent());
        }

        assertEquals("Phiên đã hết hạn, hãy đăng nhập lại.", map.get("session_expired_sign_in_again"));
        assertEquals("Mã 6 chữ số", map.get("recovery_email_otp_label"));
        assertEquals("Mã không đúng hoặc đã hết hạn", map.get("recovery_email_code_invalid"));
        assertEquals("Nếu tài khoản có email đã xác minh, hãy kiểm tra hộp thư để lấy mã mới nhất.",
                map.get("forgot_password_neutral_sent"));
        assertEquals("Hãy kiểm tra mã 6 chữ số hoặc yêu cầu mã mới.", map.get("forgot_password_code_invalid"));
        assertEquals("Đổi email hoặc số điện thoại", map.get("forgot_password_change_phone"));
        assertEquals("Hãy đặt mật khẩu trước khi gỡ phương thức đăng nhập này.", map.get("error_last_sign_in_method"));
    }
}
