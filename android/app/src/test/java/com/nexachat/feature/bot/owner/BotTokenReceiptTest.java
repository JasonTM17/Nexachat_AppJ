package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.support.BotTokenReceipt;
import com.nexachat.feature.bot.owner.model.FreshTokenEvent;
import com.nexachat.feature.bot.owner.support.TokenClipboardGuard;
import com.nexachat.feature.bot.owner.support.TokenWindowGuard;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.function.LongSupplier;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class BotTokenReceiptTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String BOT_ID = "11111111-1111-4111-8111-111111111111";
    private static final String OP_ID = "22222222-2222-4222-8222-222222222222";
    private static final String OTHER_OP_ID = "33333333-3333-4333-8333-333333333333";
    private static final String TOKEN = "nxb_11111111-1111-4111-8111-111111111111.receipt_secret_value";
    private static final long SESSION = 9L;
    private static final FreshTokenEvent.Scope SCOPE =
            new FreshTokenEvent.Scope(SESSION, BOT_ID, OP_ID);
    private static final int OTHER_FLAG = 0x00000400;

    private static final class Clock implements LongSupplier {
        long now;

        @Override
        public long getAsLong() {
            return now;
        }
    }

    private static final class FakeClipboard implements TokenClipboardGuard.ClipboardPort {
        String label = "";
        String text = "";
        boolean present;
        boolean api33;
        boolean readable = true;
        int writes;
        int clears;

        @Override
        public void setSensitiveText(CharSequence text, String label, boolean api33Plus) {
            writes++;
            this.text = text.toString();
            this.label = label;
            this.present = true;
            this.api33 = api33Plus;
        }

        @Override
        public TokenClipboardGuard.Clip read() {
            return readable && present ? new TokenClipboardGuard.Clip(label, text) : null;
        }

        @Override
        public void clear() {
            clears++;
            present = false;
            label = "";
            text = "";
        }
    }

    private static final class FakeWindow implements TokenWindowGuard.SecureWindow {
        int flags;

        FakeWindow(int flags) {
            this.flags = flags;
        }

        @Override
        public int getFlags() {
            return flags;
        }

        @Override
        public void setFlags(int flags) {
            this.flags = flags;
        }
    }

    private static final class FakeHost implements BotTokenReceipt.Host {
        final FakeWindow window;
        final TokenWindowGuard windowGuard;
        String token;
        Runnable onCopy;
        Runnable onClose;
        boolean copyEnabled;
        boolean shown;
        boolean dismissed;
        boolean lossShown;
        boolean lastCopied;
        int showCalls;
        int dismissCalls;
        int bindCalls;
        int lossCalls;
        int feedbackCalls;
        int secureFlagsAtBind = -1;
        int leasesAtBind = -1;

        FakeHost(TokenWindowGuard windowGuard, int initialFlags) {
            this.windowGuard = windowGuard;
            this.window = new FakeWindow(initialFlags);
        }

        @Override
        public TokenWindowGuard.SecureWindow secureWindow() {
            return window;
        }

        @Override
        public void setActions(Runnable onCopy, Runnable onClose) {
            this.onCopy = onCopy;
            this.onClose = onClose;
        }

        @Override
        public void setToken(CharSequence token) {
            if (token == null || token.length() == 0) {
                this.token = null;
            } else {
                this.token = token.toString();
                bindCalls++;
                secureFlagsAtBind = window.flags;
                leasesAtBind = windowGuard.activeLeases(window);
            }
        }

        @Override
        public CharSequence getToken() {
            return token;
        }

        @Override
        public void setCopyEnabled(boolean enabled) {
            copyEnabled = enabled;
        }

        @Override
        public void showCopyFeedback(boolean copied) {
            feedbackCalls++;
            lastCopied = copied;
        }

        @Override
        public void show() {
            showCalls++;
            shown = true;
        }

        @Override
        public void dismiss() {
            dismissCalls++;
            dismissed = true;
            shown = false;
        }

        @Override
        public void showLossNotice() {
            lossCalls++;
            lossShown = true;
        }
    }

    private static final class Harness {
        final Clock clock = new Clock();
        final FakeClipboard port = new FakeClipboard();
        final TokenClipboardGuard clipboard;
        final TokenWindowGuard windowGuard = new TokenWindowGuard();
        final FakeHost host;
        final BotTokenReceipt receipt;

        Harness() {
            this(OTHER_FLAG);
        }

        Harness(int initialWindowFlags) {
            clipboard = new TokenClipboardGuard(port, clock, true);
            host = new FakeHost(windowGuard, initialWindowFlags);
            receipt = new BotTokenReceipt(windowGuard, clipboard, host);
        }
    }

    private static FreshTokenEvent event() {
        return new FreshTokenEvent(SCOPE, TOKEN.toCharArray());
    }

    @Test public void receiptConsumesExactScopeEventOnceAndCannotReplay() {
        Harness h = new Harness();
        FreshTokenEvent event = event();
        assertTrue(h.receipt.show(event, SCOPE, true, true));
        assertTrue(event.isConsumed());
        assertTrue(h.host.shown);
        assertEquals(TOKEN, h.host.token);
        assertTrue(h.receipt.isActive());
        assertFalse("receipt toString must never leak token material",
                h.receipt.toString().contains(TOKEN));
        assertFalse(h.receipt.toString().contains("receipt_secret"));

        assertFalse("active receipt cannot be replayed into another bind",
                h.receipt.show(event, SCOPE, true, true));
        assertEquals(1, h.host.bindCalls);
        assertEquals(0, h.host.lossCalls);

        h.receipt.dismiss();
        assertFalse(h.receipt.isActive());
        assertFalse("consumed event cannot reopen after dismiss",
                h.receipt.show(event, SCOPE, true, true));
        assertEquals("loss requires explicit rotate guidance", 1, h.host.lossCalls);
        assertEquals(1, h.host.bindCalls);
        assertNull(h.host.token);

        // A separate controller also cannot replay the same consumed event.
        Harness second = new Harness();
        assertFalse(second.receipt.show(event, SCOPE, true, true));
        assertEquals(1, second.host.lossCalls);
        assertEquals(0, second.host.showCalls);
        assertNull(second.host.token);

        // Only an explicit new rotate operation produces a new event/token.
        FreshTokenEvent rotated = new FreshTokenEvent(
                new FreshTokenEvent.Scope(SESSION, BOT_ID, OTHER_OP_ID),
                "nxb_rotated_token".toCharArray());
        assertTrue(h.receipt.show(rotated,
                new FreshTokenEvent.Scope(SESSION, BOT_ID, OTHER_OP_ID), true, true));
        assertEquals("nxb_rotated_token", h.host.token);
    }

    @Test public void foregroundAndActiveSessionAreRequiredAndScrubEvent() {
        Harness background = new Harness();
        FreshTokenEvent backgroundEvent = event();
        assertFalse(background.receipt.show(backgroundEvent, SCOPE, false, true));
        assertTrue("background arrival scrubs the event", backgroundEvent.isCleared());
        assertEquals(0, background.host.bindCalls);
        assertEquals(0, background.host.showCalls);
        assertEquals(0, background.host.lossCalls);
        assertEquals(OTHER_FLAG, background.host.window.flags);
        assertNull(background.host.token);
        assertFalse("screen back to foreground must not show the scrubbed event",
                background.receipt.show(backgroundEvent, SCOPE, true, true));

        Harness inactive = new Harness();
        FreshTokenEvent inactiveEvent = event();
        assertFalse(inactive.receipt.show(inactiveEvent, SCOPE, true, false));
        assertTrue(inactiveEvent.isCleared());
        assertEquals(0, inactive.host.bindCalls);
        assertFalse(inactive.receipt.show(inactiveEvent, SCOPE, true, true));

        Harness active = new Harness();
        FreshTokenEvent event = event();
        assertTrue(active.receipt.show(event, SCOPE, true, true));
        active.receipt.onBackground();
        assertFalse(active.receipt.isActive());
        assertNull(active.host.token);
        assertNull(active.host.onCopy);
        assertNull(active.host.onClose);
        assertFalse(active.host.copyEnabled);
        assertEquals(0, active.windowGuard.activeLeases(active.host.window));
        assertEquals(OTHER_FLAG, active.host.window.flags);
        assertTrue(active.host.dismissed);
        assertFalse(active.receipt.copy());
        assertFalse(active.receipt.show(event, SCOPE, true, true));
        assertEquals(1, active.host.bindCalls);
    }

    @Test public void invalidScopeDropsEventWithoutShowingTokenOrLease() {
        FreshTokenEvent.Scope[] wrongScopes = {
                new FreshTokenEvent.Scope(SESSION + 1, BOT_ID, OP_ID),
                new FreshTokenEvent.Scope(SESSION, "other-bot", OP_ID),
                new FreshTokenEvent.Scope(SESSION, BOT_ID, "other-op")
        };
        for (FreshTokenEvent.Scope wrong : wrongScopes) {
            Harness h = new Harness();
            FreshTokenEvent event = event();
            assertFalse(h.receipt.show(event, wrong, true, true));
            assertTrue("mismatched scope scrubs event", event.isCleared());
            assertEquals(0, h.host.bindCalls);
            assertEquals(0, h.host.showCalls);
            assertEquals(0, h.host.lossCalls);
            assertEquals(OTHER_FLAG, h.host.window.flags);
            assertEquals(0, h.windowGuard.activeLeases(h.host.window));
            assertNull(h.host.token);
        }

        Harness nullScope = new Harness();
        FreshTokenEvent nullScopeEvent = event();
        assertFalse(nullScope.receipt.show(nullScopeEvent, null, true, true));
        assertTrue(nullScopeEvent.isCleared());
        assertFalse(nullScope.receipt.show(event(), null, true, true));
        assertEquals(0, nullScope.host.bindCalls);
        assertFalse("null event is a no-op", nullScope.receipt.show(null, SCOPE, true, true));
    }

    @Test public void secureLeaseIsAppliedBeforeBindAndRestoredOnEveryExit() {
        String[] exits = {"dismiss", "background", "destroy", "session", "close"};
        for (String exit : exits) {
            Harness h = new Harness();
            FreshTokenEvent event = event();
            assertTrue(h.receipt.show(event, SCOPE, true, true));
            assertEquals("secure flag set before token bind",
                    OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, h.host.secureFlagsAtBind);
            assertEquals("lease owned before token bind", 1, h.host.leasesAtBind);
            assertEquals(1, h.windowGuard.activeLeases(h.host.window));
            assertEquals(TOKEN, h.host.token);
            assertNotNull(h.host.onCopy);
            assertNotNull(h.host.onClose);

            switch (exit) {
                case "dismiss": h.receipt.dismiss(); break;
                case "background": h.receipt.onBackground(); break;
                case "destroy": h.receipt.onDestroy(); break;
                case "session": h.receipt.onSessionChanged(); break;
                default: h.receipt.onDismiss(); break;
            }
            assertFalse(exit + " must deactivate receipt", h.receipt.isActive());
            assertNull(exit + " must clear token text", h.host.token);
            assertNull(exit + " must clear copy listener", h.host.onCopy);
            assertNull(exit + " must clear close listener", h.host.onClose);
            assertFalse(exit + " must disable copy", h.host.copyEnabled);
            assertEquals(1, h.host.bindCalls);
            assertEquals(0, h.windowGuard.activeLeases(h.host.window));
            assertEquals(exit + " restores only the owned secure bit",
                    OTHER_FLAG, h.host.window.flags);
            assertFalse(h.receipt.copy());
        }
    }

    @Test public void preexistingSecureAndOverlappingOwnerLeaseArePreserved() {
        int secureOther = TokenWindowGuard.FLAG_SECURE | OTHER_FLAG;
        Harness h = new Harness(secureOther);
        TokenWindowGuard.Lease external = h.windowGuard.acquire(h.host.window);

        FreshTokenEvent event = event();
        assertTrue(h.receipt.show(event, SCOPE, true, true));
        assertEquals(secureOther, h.host.secureFlagsAtBind);
        assertEquals(2, h.host.leasesAtBind);

        h.receipt.dismiss();
        assertEquals("external owner keeps secure set", 1,
                h.windowGuard.activeLeases(h.host.window));
        assertEquals(secureOther, h.host.window.flags);

        external.release();
        assertEquals("original secure bit remains after last owner",
                secureOther, h.host.window.flags);
    }

    @Test public void copyUsesHelperScopedValidationAndLeavesClipForExternalPaste() {
        Harness h = new Harness();
        assertTrue(h.receipt.show(event(), SCOPE, true, true));
        assertTrue(h.receipt.copy(SCOPE, true, true));
        assertEquals(1, h.port.writes);
        assertEquals(TOKEN, h.port.text);
        assertFalse("opaque nonce label must not be the token",
                h.port.label.equals(TOKEN));
        assertTrue(h.port.api33);

        // Button path shows non-secret localized copy feedback.
        assertNotNull(h.host.onCopy);
        h.host.onCopy.run();
        assertEquals(2, h.port.writes);
        assertEquals(1, h.host.feedbackCalls);
        assertTrue(h.host.lastCopied);

        // Invalid scope/foreground/session can never copy.
        int writes = h.port.writes;
        assertFalse(h.receipt.copy(new FreshTokenEvent.Scope(SESSION, BOT_ID, OTHER_OP_ID),
                true, true));
        assertFalse(h.receipt.copy(SCOPE, false, true));
        assertFalse(h.receipt.copy(SCOPE, true, false));
        assertFalse(h.receipt.copy(null, true, true));
        assertEquals(writes, h.port.writes);

        // Dismiss/background scrub the screen but keep the clip for external paste.
        h.receipt.onBackground();
        assertEquals("no clipboard clear on background", 0, h.port.clears);
        assertTrue(h.port.present);
        assertEquals(TOKEN, h.port.text);
        assertFalse(h.receipt.copy());
        assertFalse(h.receipt.copy(SCOPE, true, true));
        assertEquals(writes, h.port.writes);

        // Resume retries expiry only after the last-copy 120s deadline.
        h.clock.now = TokenClipboardGuard.EXPIRY_MS - 1;
        h.receipt.onResume();
        assertEquals(0, h.port.clears);
        h.clock.now = TokenClipboardGuard.EXPIRY_MS;
        h.receipt.onResume();
        assertEquals(1, h.port.clears);
        assertFalse(h.port.present);
    }

    @Test public void sessionChangeClearsOnlyOwnedClipAndReceiptState() {
        Harness h = new Harness();
        assertTrue(h.receipt.show(event(), SCOPE, true, true));
        assertTrue(h.receipt.copy());
        assertTrue(h.clipboard.hasOwnedClip());

        h.receipt.onSessionChanged();
        assertEquals(1, h.port.clears);
        assertFalse(h.port.present);
        assertFalse(h.clipboard.hasOwnedClip());
        assertNull(h.host.token);
        assertEquals(0, h.windowGuard.activeLeases(h.host.window));

        Harness changed = new Harness();
        assertTrue(changed.receipt.show(event(), SCOPE, true, true));
        assertTrue(changed.receipt.copy());
        changed.port.label = "another-user-clip";
        changed.port.text = "my new clipboard";
        changed.receipt.onSessionChanged();
        assertEquals("newer user clip is never cleared", 0, changed.port.clears);
        assertEquals("my new clipboard", changed.port.text);
    }

    @Test public void noPersistedTokenOrRestorableArgsAndResourcesAreUsed() throws Exception {
        assertFalse(java.io.Serializable.class.isAssignableFrom(BotTokenReceipt.class));
        assertFalse("receipt must not be a restorable DialogFragment",
                androidx.fragment.app.Fragment.class.isAssignableFrom(BotTokenReceipt.class));
        for (Field field : BotTokenReceipt.class.getDeclaredFields()) {
            String type = field.getType().getName();
            String name = field.getName().toLowerCase(java.util.Locale.ROOT);
            assertFalse("no token stored in controller field", name.contains("token"));
            assertFalse("no bundle args storage", type.contains("Bundle"));
            assertFalse("no SavedState storage", type.contains("SavedState"));
            assertFalse("no persisted state storage", type.contains("SharedPreferences"));
            assertFalse("no static token/secret fields", Modifier.isStatic(field.getModifiers())
                    && (name.contains("token") || name.contains("secret")));
        }

        String source = readSource(
                "src/main/java/com/nexachat/feature/bot/owner/support/BotTokenReceipt.java");
        assertTrue(source.contains("R.layout.dialog_bot_token"));
        assertTrue(source.contains("MaterialAlertDialogBuilder"));
        assertTrue(source.contains("R.string.bot_token_title"));
        assertTrue(source.contains("R.string.bot_token_copied"));
        assertTrue(source.contains("R.string.bot_token_lost"));
        assertTrue(source.contains("R.string.bot_token_close"));
        assertTrue(source.contains("setSaveEnabled(false)"));
        assertTrue(source.contains("setFreezesText(false)"));
        assertTrue(source.contains("setSaveFromParentEnabled(false)"));
        assertTrue(source.contains("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS"));
        assertFalse(source.contains("android.util.Log"));
        assertFalse(source.contains("Snackbar"));
        assertFalse(source.contains("Toast"));
        assertFalse(source.contains("DialogFragment"));
        assertFalse(source.contains("setArguments"));
        assertFalse(source.contains("SavedStateHandle"));
        assertFalse(source.contains("onSaveInstanceState"));
        assertFalse(source.contains("SharedPreferences"));
        assertFalse(source.contains("Copy and store this token now"));
        assertFalse(source.contains("Token copied. Paste"));
        assertFalse(source.contains("This token cannot be shown again"));
    }

    @Test public void layoutDisablesRestorationAutofillAndEllipsisWithResourceText() throws Exception {
        Document layout = parse("src/main/res/layout/dialog_bot_token.xml");
        Element root = byId(layout, "botTokenContainer");
        assertNotNull("root container", root);
        assertEquals("noExcludeDescendants", root.getAttributeNS(ANDROID, "importantForAutofill"));

        Element body = byId(layout, "botTokenBody");
        assertEquals("@string/bot_token_body", body.getAttributeNS(ANDROID, "text"));

        Element token = byId(layout, "botTokenText");
        assertNotNull("token TextView", token);
        assertEquals("false", token.getAttributeNS(ANDROID, "saveEnabled"));
        assertEquals("false", token.getAttributeNS(ANDROID, "freezesText"));
        assertEquals("true", token.getAttributeNS(ANDROID, "textIsSelectable"));
        assertEquals("false", token.getAttributeNS(ANDROID, "singleLine"));
        assertEquals("none", token.getAttributeNS(ANDROID, "ellipsize"));
        assertEquals("no", token.getAttributeNS(ANDROID, "importantForAutofill"));
        assertEquals("match_parent", token.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("wrap_content", token.getAttributeNS(ANDROID, "layout_height"));
        assertTrue("token text is bound at runtime only",
                token.getAttributeNS(ANDROID, "text").isEmpty());

        Element feedback = byId(layout, "botTokenFeedback");
        assertEquals("gone", feedback.getAttributeNS(ANDROID, "visibility"));

        Element copy = byId(layout, "botTokenCopyButton");
        assertEquals("@style/Widget.NexaChat.Button", copy.getAttribute("style"));
        assertEquals("@string/bot_token_copy", copy.getAttributeNS(ANDROID, "text"));
        assertEquals("@dimen/min_touch_target", copy.getAttributeNS(ANDROID, "minHeight"));

        Element close = byId(layout, "botTokenCloseButton");
        assertEquals("@style/Widget.NexaChat.Button.Text", close.getAttribute("style"));
        assertEquals("@string/bot_token_close", close.getAttributeNS(ANDROID, "text"));
        assertEquals("@dimen/min_touch_target", close.getAttributeNS(ANDROID, "minHeight"));

        NodeList views = layout.getElementsByTagName("*");
        for (int i = 0; i < views.getLength(); i++) {
            Element view = (Element) views.item(i);
            String text = view.getAttributeNS(ANDROID, "text");
            if (!text.isEmpty()) {
                assertTrue("layout copy must come from localized resources: " + text,
                        text.startsWith("@string/"));
            }
        }
    }

    @Test public void localizedResourcesContainExactReceiptCopyAndPhasePrefixes() throws Exception {
        Document en = parse("src/main/res/values/strings.xml");
        Document vi = parse("src/main/res/values-vi/strings.xml");

        assertExact(en, "bot_token_title", "Bot token");
        assertExact(vi, "bot_token_title", "Token của bot");
        assertExact(en, "bot_token_body",
                "Copy and store this token now. It is shown only once. Anyone with it can control your bot.");
        assertExact(vi, "bot_token_body",
                "Sao chép và lưu token ngay. Token chỉ hiển thị một lần. Người có token có thể điều khiển bot của bạn.");
        assertExact(en, "bot_token_copy", "Copy token");
        assertExact(vi, "bot_token_copy", "Sao chép token");
        assertExact(en, "bot_token_close", "Close token details");
        assertExact(vi, "bot_token_close", "Đóng thông tin token");
        assertExact(en, "bot_token_copied",
                "Token copied. Paste it into your bot setup now. Clipboard cleanup is attempted after 2 minutes.");
        assertExact(vi, "bot_token_copied",
                "Đã sao chép token. Dán vào cấu hình bot ngay. Ứng dụng sẽ thử xóa token khỏi bảng nhớ tạm sau 2 phút.");
        assertExact(en, "bot_token_lost",
                "This token cannot be shown again. Rotate the token to get a new one.");
        assertExact(vi, "bot_token_lost",
                "Không thể hiển thị lại token này. Đổi token để nhận token mới.");
        assertExact(en, "bot_token_uncertain",
                "The request may have completed, but the token was not received. Refresh your bot, then rotate the token if needed.");
        assertExact(vi, "bot_token_uncertain",
                "Yêu cầu có thể đã hoàn tất nhưng chưa nhận được token. Làm mới bot rồi đổi token nếu cần.");
        assertExact(en, "bot_token_active", "Token active");
        assertExact(vi, "bot_token_active", "Token đang hoạt động");
        assertExact(en, "bot_token_revoked", "Token revoked");
        assertExact(vi, "bot_token_revoked", "Đã thu hồi token");
        assertExact(en, "bot_token_rotate", "Rotate token");
        assertExact(vi, "bot_token_rotate", "Đổi token");
        assertExact(en, "bot_token_revoke", "Revoke token");
        assertExact(vi, "bot_token_revoke", "Thu hồi token");
        assertExact(en, "bot_token_rotate_confirm",
                "Rotate token? The current token will stop working. Copy the new token when it appears.");
        assertExact(vi, "bot_token_rotate_confirm",
                "Đổi token? Token hiện tại sẽ ngừng hoạt động. Sao chép token mới khi hiển thị.");
        assertExact(en, "bot_token_revoke_confirm",
                "Revoke token? Your bot will stop receiving and sending messages until you rotate its token. Pending updates are kept.");
        assertExact(vi, "bot_token_revoke_confirm",
                "Thu hồi token? Bot sẽ ngừng nhận và gửi tin nhắn cho đến khi bạn đổi token. Lệnh đang chờ được giữ lại.");

        String[] prefixes = {"bot_owner_", "bot_discovery_", "bot_delivery_", "bot_token_"};
        for (Document doc : new Document[]{en, vi}) {
            Set<String> names = stringNames(doc);
            for (String prefix : prefixes) {
                assertTrue("phase copy prefix present: " + prefix,
                        names.stream().anyMatch(name -> name.startsWith(prefix)));
            }
        }
        assertExact(en, "bot_owner_title", "My Bots");
        assertExact(vi, "bot_owner_title", "Bot của tôi");
        assertExact(en, "bot_owner_delete_confirm",
                "Delete %1$s? Its token and pending updates will be removed. Existing chat messages remain.");
        assertExact(vi, "bot_owner_delete_confirm",
                "Xóa %1$s? Token và lệnh đang chờ sẽ bị xóa. Tin nhắn đã có trong cuộc trò chuyện được giữ lại.");
        assertExact(en, "bot_delivery_secret_keep", "Keep current secret");
        assertExact(vi, "bot_delivery_secret_keep", "Giữ khóa xác thực hiện tại");
        assertExact(en, "bot_discovery_search_hint", "Search by username");
        assertExact(vi, "bot_discovery_search_hint", "Tìm theo tên người dùng");
        assertEquals("duplicate string keys in EN", stringNames(en).size(),
                allStringKeys(en).size());
        assertEquals("duplicate string keys in VI", stringNames(vi).size(),
                allStringKeys(vi).size());
    }

    private static void assertExact(Document doc, String name, String expected) {
        Element item = findString(doc, name);
        assertNotNull("missing resource " + name, item);
        assertEquals(name, expected, item.getTextContent());
    }

    private static Element findString(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element item = (Element) nodes.item(i);
            if (name.equals(item.getAttribute("name"))) {
                return item;
            }
        }
        return null;
    }

    private static Set<String> stringNames(Document doc) {
        Set<String> names = new HashSet<>();
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            names.add(((Element) nodes.item(i)).getAttribute("name"));
        }
        return names;
    }

    private static java.util.List<String> allStringKeys(Document doc) {
        java.util.List<String> names = new java.util.ArrayList<>();
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            names.add(((Element) nodes.item(i)).getAttribute("name"));
        }
        return names;
    }

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (element.getAttributeNS(ANDROID, "id").endsWith("/" + id)) {
                return element;
            }
        }
        return null;
    }

    private static Document parse(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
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
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
