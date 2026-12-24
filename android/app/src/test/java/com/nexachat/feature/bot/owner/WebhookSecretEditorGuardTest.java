package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import com.nexachat.feature.bot.owner.support.TokenWindowGuard;
import com.nexachat.feature.bot.owner.model.WebhookSecretDraft;
import com.nexachat.feature.bot.owner.support.WebhookSecretEditorGuard;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.DeliveryDraft;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class WebhookSecretEditorGuardTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String WEBHOOK_URL = "https://bot.example.com/hook";
    private static final int OTHER_FLAG = 0x00000400;

    private static final class FakeWindow implements TokenWindowGuard.SecureWindow {
        int flags;
        final List<Integer> setCalls = new ArrayList<>();

        FakeWindow(int flags) {
            this.flags = flags;
        }

        @Override public int getFlags() { return flags; }

        @Override public void setFlags(int flags) {
            this.flags = flags;
            setCalls.add(flags);
        }
    }

    private static final class FakeEditor implements WebhookSecretEditorGuard.EditorPort {
        final FakeWindow window;
        final TokenWindowGuard guard;
        boolean saveEnabled = true;
        boolean freezesText = true;
        boolean saveFromParent = true;
        int importantForAutofill = 0;
        String[] autofillHints = new String[]{"username"};
        int inputType = 0;
        int imeOptions = 0;
        int clearCount;
        int clearFocusCount;
        String text = "";
        int flagsAtFirstBind = -1;
        int leasesAtFirstBind = -1;
        boolean configured;

        FakeEditor(FakeWindow window, TokenWindowGuard guard) {
            this.window = window;
            this.guard = guard;
        }

        private void recordFirstBind() {
            if (!configured) {
                configured = true;
                flagsAtFirstBind = window.getFlags();
                leasesAtFirstBind = guard.activeLeases(window);
            }
        }

        @Override public void setSaveEnabled(boolean enabled) {
            recordFirstBind();
            saveEnabled = enabled;
        }

        @Override public void setFreezesText(boolean freezesText) {
            recordFirstBind();
            this.freezesText = freezesText;
        }

        @Override public void setSaveFromParentEnabled(boolean enabled) {
            recordFirstBind();
            saveFromParent = enabled;
        }

        @Override public void setImportantForAutofill(int mode) {
            recordFirstBind();
            importantForAutofill = mode;
        }

        @Override public void setAutofillHints(String[] hints) {
            recordFirstBind();
            autofillHints = hints;
        }

        @Override public void setInputType(int inputType) {
            recordFirstBind();
            this.inputType = inputType;
        }

        @Override public void setImeOptions(int imeOptions) {
            recordFirstBind();
            this.imeOptions = imeOptions;
        }

        @Override public void clearText() {
            recordFirstBind();
            clearCount++;
            text = "";
        }

        @Override public void clearFocus() {
            recordFirstBind();
            clearFocusCount++;
        }
    }

    private static final class FakeContainer implements WebhookSecretEditorGuard.ContainerPort {
        boolean saveFromParent = true;
        int importantForAutofill = 0;

        @Override public void setSaveFromParentEnabled(boolean enabled) {
            saveFromParent = enabled;
        }

        @Override public void setImportantForAutofill(int mode) {
            importantForAutofill = mode;
        }
    }

    @Test public void disablesSecretSavedStateAndAutofill() throws Exception {
        TokenWindowGuard windowGuard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(0);
        FakeEditor editor = new FakeEditor(window, windowGuard);
        FakeContainer container = new FakeContainer();
        WebhookSecretEditorGuard guard = new WebhookSecretEditorGuard(
                windowGuard, window, editor, container);
        WebhookSecretDraft draft = new WebhookSecretDraft(true);
        assertTrue(guard.open(draft));
        assertFalse(editor.saveEnabled);
        assertFalse(editor.freezesText);
        assertFalse(editor.saveFromParent);
        assertEquals(WebhookSecretEditorGuard.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,
                editor.importantForAutofill);
        assertNotNull(editor.autofillHints);
        assertEquals("no autofill hints", 0, editor.autofillHints.length);
        assertEquals(WebhookSecretEditorGuard.TYPE_TEXT
                        | WebhookSecretEditorGuard.TYPE_TEXT_VARIATION_PASSWORD
                        | WebhookSecretEditorGuard.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                editor.inputType);
        assertEquals(WebhookSecretEditorGuard.IME_FLAG_NO_PERSONALIZED_LEARNING,
                editor.imeOptions);
        assertFalse(container.saveFromParent);
        assertEquals(WebhookSecretEditorGuard.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,
                container.importantForAutofill);
        assertTrue("secret text is cleared before binding", editor.clearCount >= 1);
        assertTrue(editor.text.isEmpty());
        assertTrue(editor.clearFocusCount >= 1);

        Document layout = parse("src/main/res/layout/view_bot_owner_delivery.xml");
        Element secretLayout = byId(layout, "botDeliverySecretLayout");
        Element secretInput = byId(layout, "botDeliverySecretInput");
        assertNotNull(secretLayout);
        assertNotNull(secretInput);
        assertEquals("noExcludeDescendants",
                secretLayout.getAttributeNS(ANDROID, "importantForAutofill"));
        assertEquals("false", secretLayout.getAttributeNS(ANDROID, "saveEnabled"));
        assertEquals("false", secretInput.getAttributeNS(ANDROID, "saveEnabled"));
        assertEquals("false", secretInput.getAttributeNS(ANDROID, "freezesText"));
        assertEquals("noExcludeDescendants",
                secretInput.getAttributeNS(ANDROID, "importantForAutofill"));
        assertEquals("", secretInput.getAttributeNS(ANDROID, "autofillHints"));
        String inputType = secretInput.getAttributeNS(ANDROID, "inputType");
        assertTrue(inputType.contains("textPassword"));
        assertTrue(inputType.contains("textNoSuggestions"));
        assertEquals("flagNoPersonalizedLearning",
                secretInput.getAttributeNS(ANDROID, "imeOptions"));

        String source = readSource(
                "src/main/java/com/nexachat/feature/bot/owner/support/WebhookSecretEditorGuard.java");
        assertTrue(source.contains("setSaveEnabled(false)"));
        assertTrue(source.contains("setFreezesText(false)"));
        assertTrue(source.contains("setSaveFromParentEnabled(false)"));
        assertTrue(source.contains("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS"));
        assertTrue(source.contains("setAutofillHints(new String[0])"));
        assertTrue(source.contains("TYPE_TEXT_VARIATION_PASSWORD"));
        assertTrue(source.contains("TYPE_TEXT_FLAG_NO_SUGGESTIONS"));
        assertTrue(source.contains("IME_FLAG_NO_PERSONALIZED_LEARNING"));
        assertTrue(source.contains("acquired = windowGuard.acquire(window)"));
        assertTrue(source.contains("onSaveFailed"));
        assertTrue(source.contains("onSaveSucceeded"));
        assertTrue(source.contains("onSessionChanged"));
        assertTrue(source.contains("onBackground"));
        assertTrue(source.contains("onDestroy"));
        assertFalse("guard never sets secret text", source.contains("setText("));
        assertFalse(source.contains("android.util.Log"));
        assertFalse(source.contains("getMessage()"));
        assertFalse(source.contains("Snackbar"));
        assertFalse(source.contains("SharedPreferences"));
        assertFalse(source.contains("SavedStateHandle"));
        assertFalse(source.contains("onSaveInstanceState"));
    }

    @Test public void ownsSecureWindowWhileVisible() {
        TokenWindowGuard windowGuard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);
        FakeEditor editor = new FakeEditor(window, windowGuard);
        FakeContainer container = new FakeContainer();
        WebhookSecretEditorGuard guard = new WebhookSecretEditorGuard(
                windowGuard, window, editor, container);
        WebhookSecretDraft draft = new WebhookSecretDraft(false);
        assertTrue(guard.open(draft));
        assertTrue(guard.isActive());
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        assertEquals(1, windowGuard.activeLeases(window));
        assertEquals("secure lease already exists before the first field bind",
                OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, editor.flagsAtFirstBind);
        assertEquals(1, editor.leasesAtFirstBind);

        guard.close(WebhookSecretEditorGuard.CloseReason.TAB_EXIT);
        assertFalse(guard.isActive());
        assertEquals("only the owned secure bit is restored", OTHER_FLAG, window.flags);
        assertEquals(0, windowGuard.activeLeases(window));

        assertTrue(guard.open(draft));
        assertTrue(guard.isActive());
        assertTrue((window.flags & TokenWindowGuard.FLAG_SECURE) != 0);
        guard.onSaveSucceeded(true);
        assertFalse(guard.isActive());
        assertEquals(OTHER_FLAG, window.flags);
        assertEquals(0, windowGuard.activeLeases(window));
    }

    @Test public void clearsSecretOnFailurePreservesNonSecretDraft() {
        TokenWindowGuard windowGuard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(0);
        FakeEditor editor = new FakeEditor(window, windowGuard);
        FakeContainer container = new FakeContainer();
        WebhookSecretEditorGuard guard = new WebhookSecretEditorGuard(
                windowGuard, window, editor, container);
        WebhookSecretDraft draft = new WebhookSecretDraft(false);
        assertTrue(guard.open(draft));
        assertTrue(guard.setSecret("first_secret_1"));
        editor.text = "first_secret_1";
        assertTrue(guard.hasSecret());
        assertFalse(guard.toString().contains("first_secret_1"));
        assertTrue(guard.toString().contains("<redacted>"));

        DeliveryDraft nonSecret = new DeliveryDraft(MyBotsViewModel.MODE_WEBHOOK,
                WEBHOOK_URL, MyBotsViewModel.SECRET_ACTION_REPLACE, true);
        int clearsBefore = editor.clearCount;
        guard.onSaveFailed(MyBotsRepository.Failure.offline(false));

        assertFalse(guard.isActive());
        assertFalse(guard.hasSecret());
        assertEquals("", editor.text);
        assertTrue(editor.clearCount > clearsBefore);
        assertEquals(0, windowGuard.activeLeases(window));
        assertEquals(0, window.flags);
        assertEquals(WebhookSecretDraft.Action.REPLACE, draft.getAction());
        assertFalse("secret buffer scrubbed on failure", draft.hasSecret());
        assertNull("REPLACE requires re-entering the secret after failure",
                draft.buildRequest(nonSecret.getUrl(), nonSecret.isDropPendingUpdates()));
        assertEquals("non-secret draft mode is untouched",
                MyBotsViewModel.MODE_WEBHOOK, nonSecret.getMode());
        assertEquals("non-secret draft URL is untouched", WEBHOOK_URL, nonSecret.getUrl());
        assertTrue("non-secret drop flag is untouched", nonSecret.isDropPendingUpdates());
        assertEquals(MyBotsViewModel.SECRET_ACTION_REPLACE, nonSecret.getSecretAction());
        assertFalse("stored secret can never be refilled from the guard",
                guard.setSecret("second_secret"));
    }

    @Test public void clearsBackgroundDestroySession() {
        for (WebhookSecretEditorGuard.CloseReason reason :
                new WebhookSecretEditorGuard.CloseReason[]{
                        WebhookSecretEditorGuard.CloseReason.BACKGROUND,
                        WebhookSecretEditorGuard.CloseReason.DESTROY,
                        WebhookSecretEditorGuard.CloseReason.TAB_EXIT,
                        WebhookSecretEditorGuard.CloseReason.SESSION}) {
            TokenWindowGuard windowGuard = new TokenWindowGuard();
            FakeWindow window = new FakeWindow(OTHER_FLAG);
            FakeEditor editor = new FakeEditor(window, windowGuard);
            FakeContainer container = new FakeContainer();
            WebhookSecretEditorGuard guard = new WebhookSecretEditorGuard(
                    windowGuard, window, editor, container);
            WebhookSecretDraft draft = new WebhookSecretDraft(true);
            assertTrue(guard.open(draft));
            assertTrue(guard.chooseAction(WebhookSecretDraft.Action.REPLACE));
            assertTrue(guard.setSecret("typed_secret_1"));
            editor.text = "typed_secret_1";
            guard.close(reason);
            assertFalse("closed for " + reason, guard.isActive());
            assertFalse(guard.hasSecret());
            assertEquals("editor cleared for " + reason, "", editor.text);
            assertTrue(editor.clearCount >= 2);
            assertEquals("lease released for " + reason,
                    0, windowGuard.activeLeases(window));
            assertEquals("flags restored for " + reason, OTHER_FLAG, window.flags);
            assertFalse("draft secret scrubbed for " + reason, draft.hasSecret());
            if (reason == WebhookSecretEditorGuard.CloseReason.SESSION) {
                assertFalse("session invalidation drops configured state",
                        draft.isSecretConfigured());
                assertEquals(WebhookSecretDraft.Action.REPLACE, draft.getAction());
            }
        }
    }

    @Test public void overlappingWindowOwners() {
        TokenWindowGuard shared = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);
        FakeEditor editorOne = new FakeEditor(window, shared);
        FakeEditor editorTwo = new FakeEditor(window, shared);
        WebhookSecretEditorGuard first = new WebhookSecretEditorGuard(
                shared, window, editorOne, new FakeContainer());
        WebhookSecretEditorGuard second = new WebhookSecretEditorGuard(
                shared, window, editorTwo, new FakeContainer());

        assertTrue(first.open(new WebhookSecretDraft(false)));
        assertTrue(second.open(new WebhookSecretDraft(false)));
        assertEquals(2, shared.activeLeases(window));
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);

        first.close(WebhookSecretEditorGuard.CloseReason.TAB_EXIT);
        assertEquals("second owner still holds the secure lease",
                OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        assertEquals(1, shared.activeLeases(window));
        assertTrue(second.isActive());

        second.close(WebhookSecretEditorGuard.CloseReason.DESTROY);
        assertEquals(OTHER_FLAG, window.flags);
        assertEquals(0, shared.activeLeases(window));

        FakeWindow preSecure = new FakeWindow(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE);
        WebhookSecretEditorGuard third = new WebhookSecretEditorGuard(
                shared, preSecure, new FakeEditor(preSecure, shared), new FakeContainer());
        assertTrue(third.open(new WebhookSecretDraft(true)));
        third.onSaveSucceeded(true);
        assertEquals("pre-existing secure bit stays set after last owned release",
                OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, preSecure.flags);
        assertEquals(0, shared.activeLeases(preSecure));
    }

    @Test public void guardIsWiredIntoReachableDeliveryEditor() throws Exception {
        String fragment = readSource(
                "src/main/java/com/nexachat/feature/bot/owner/ui/BotManageFragment.java");
        assertTrue(fragment.contains("new WebhookSecretEditorGuard("));
        assertTrue(fragment.contains("new GuardSecretSession(guard)"));
        assertTrue(fragment.contains("secretSession = createSecretSession(view)"));
        assertTrue(fragment.contains("return new GuardSecretSession(guard)"));
        assertTrue(fragment.contains("secretEditor.open("));
        assertTrue(fragment.contains("secretEditor.chooseAction("));
        assertTrue(fragment.contains("secretEditor.setSecret("));
        assertTrue(fragment.contains("secretEditor.buildRequest("));
        assertTrue(fragment.contains("secretEditor.onSaveSucceeded("));
        assertTrue(fragment.contains("secretEditor.onSaveFailed("));
        assertTrue(fragment.contains("secretEditor.close("));
        assertTrue(fragment.contains("CloseReason.TAB_EXIT"));
        assertTrue(fragment.contains("CloseReason.BACKGROUND"));
        assertTrue(fragment.contains("CloseReason.DESTROY"));
        assertTrue(fragment.contains("CloseReason.SESSION"));
        assertTrue(fragment.contains("controller.onBackground()"));
        assertTrue(fragment.contains("controller.onDestroy()"));
        assertTrue(fragment.contains("controller.update(state)"));
        assertTrue(fragment.contains("R.id.botDeliverySecretInput"));
        assertTrue(fragment.contains("R.id.botDeliverySecretLayout"));
        assertFalse("Task 1 direct wiring is replaced", fragment.contains("DirectSecretSession"));
        assertFalse(fragment.contains("getMessage()"));
        assertFalse(fragment.contains("android.util.Log"));
        assertFalse(fragment.contains("Snackbar"));

        String guard = readSource(
                "src/main/java/com/nexachat/feature/bot/owner/support/WebhookSecretEditorGuard.java");
        assertFalse(guard.contains("setText("));
        assertTrue(guard.contains("toString()"));
        assertTrue(guard.contains("<redacted>"));
    }

    private static Document parse(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(path.toFile());
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }

    private static String readSource(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (element.getAttributeNS(ANDROID, "id").endsWith("/" + id)) return element;
        }
        return null;
    }
}
