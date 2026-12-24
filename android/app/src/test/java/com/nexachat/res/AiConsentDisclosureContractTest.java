package com.nexachat.res;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Contract for the account-level external AI consent disclosure and the
 * related Ask/translation error copy described in the client audit.
 */
public final class AiConsentDisclosureContractTest {

    private File resDir;
    private File sourceDir;

    @Before
    public void setUp() {
        resDir = firstExisting(
                new File("src/main/res"),
                new File("app/src/main/res"),
                new File("android/app/src/main/res"));
        sourceDir = firstExisting(
                new File("src/main/java"),
                new File("app/src/main/java"),
                new File("android/app/src/main/java"));
        assertNotNull("res directory", resDir);
        assertNotNull("source directory", sourceDir);
    }

    @Test
    public void accountConsentCopyDisclosesAskSummaryAndTranslation() throws Exception {
        File enSummary = new File(resDir, "values/strings_summary.xml");
        File viSummary = new File(resDir, "values-vi/strings_summary.xml");

        String enTitle = stringValue(enSummary, "settings_ai_summary_consent_title");
        String viTitle = stringValue(viSummary, "settings_ai_summary_consent_title");
        String enDialogTitle = stringValue(enSummary, "dialog_ai_consent_title");
        String viDialogTitle = stringValue(viSummary, "dialog_ai_consent_title");
        String enMessage = lowercase(stringValue(enSummary, "dialog_ai_consent_message"));
        String viMessage = lowercase(stringValue(viSummary, "dialog_ai_consent_message"));

        assertTrue(enTitle, lowercase(enTitle).contains("external ai"));
        assertTrue(enTitle, lowercase(enTitle).contains("features"));
        assertTrue(viTitle, viTitle.contains("Tính năng AI"));
        assertTrue(enDialogTitle, lowercase(enDialogTitle).contains("external ai"));
        assertTrue(viDialogTitle, viDialogTitle.contains("AI"));

        assertTrue(enMessage, enMessage.contains("ask questions"));
        assertTrue(enMessage, enMessage.contains("verified"));
        assertTrue(enMessage, enMessage.contains("summar"));
        assertTrue(enMessage, enMessage.contains("full text"));
        assertTrue(enMessage, enMessage.contains("translat"));
        assertTrue(enMessage, enMessage.contains("mask"));

        assertTrue(viMessage, viMessage.contains("câu hỏi"));
        assertTrue(viMessage, viMessage.contains("xác minh"));
        assertTrue(viMessage, viMessage.contains("tóm tắt"));
        assertTrue(viMessage, viMessage.contains("toàn bộ"));
        assertTrue(viMessage, viMessage.contains("dịch"));
        assertTrue(viMessage, viMessage.contains("che"));
    }

    @Test
    public void profileAndTranslationConsentReferenceTheBroadLabel() throws Exception {
        String profile = read(new File(sourceDir, "com/nexachat/feature/profile/ui/ProfileFragment.java"));
        String binder = read(new File(sourceDir,
                "com/nexachat/feature/chat/adapter/MessageBubbleBinder.java"));
        assertTrue(profile.contains("R.string.settings_ai_summary_consent_title"));
        assertTrue(profile.contains("R.string.dialog_ai_consent_title"));
        assertTrue(profile.contains("R.string.dialog_ai_consent_message"));
        assertTrue(binder.contains("R.string.translation_error_consent"));
        assertTrue(binder.contains("R.string.settings_ai_summary_consent_title"));

        String enError = stringValue(new File(resDir, "values/strings.xml"), "translation_error_consent");
        String viError = stringValue(new File(resDir, "values-vi/strings.xml"), "translation_error_consent");
        assertTrue(enError.contains("%1$s"));
        assertTrue(viError.contains("%1$s"));
    }

    @Test
    public void optedOutCopyDescribesTheSendersPerChatExclusion() throws Exception {
        String en = lowercase(stringValue(new File(resDir, "values/strings.xml"),
                "translation_error_opted_out"));
        String vi = stringValue(new File(resDir, "values-vi/strings.xml"),
                "translation_error_opted_out");
        assertTrue(en, en.contains("excluded"));
        assertFalse(en, en.contains("turned off"));
        assertTrue(vi, vi.contains("Người gửi"));
        assertFalse(vi, vi.contains("đang tắt"));
    }

    @Test
    public void promptInjectionHasDedicatedBlockedCopyAndMapping() throws Exception {
        String en = lowercase(stringValue(new File(resDir, "values/strings.xml"), "ask_blocked"));
        String vi = stringValue(new File(resDir, "values-vi/strings.xml"), "ask_blocked");
        assertTrue(en, en.contains("blocked") && en.contains("safety"));
        assertTrue(vi, vi.contains("bộ lọc an toàn") || vi.contains("bị chặn"));
        assertFalse(en.contains("add a name"));

        String fragment = read(new File(sourceDir,
                "com/nexachat/feature/ask/ui/AskBottomSheetFragment.java"));
        String mapper = read(new File(sourceDir,
                "com/nexachat/feature/ask/model/AskErrorMapper.java"));
        assertTrue(fragment.contains("case BLOCKED -> R.string.ask_blocked"));
        assertTrue(mapper.contains("\"PROMPT_INJECTION\" -> AskError.BLOCKED"));
    }

    private static File firstExisting(File... candidates) {
        for (File candidate : candidates) {
            if (candidate.isDirectory()) {
                return candidate;
            }
        }
        return null;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static String lowercase(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private static String stringValue(File file, String key) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        Document doc = factory.newDocumentBuilder().parse(file);
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (key.equals(element.getAttribute("name"))) {
                return element.getTextContent();
            }
        }
        throw new AssertionError("Missing string resource " + key + " in " + file);
    }
}
