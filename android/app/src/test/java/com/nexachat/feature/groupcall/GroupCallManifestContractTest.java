package com.nexachat.feature.groupcall;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Manifest, lifecycle, notification, and security-invariant contracts for Android group calls. */
public final class GroupCallManifestContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String TOOLS = "http://schemas.android.com/tools";

    @Test
    public void manifestDeclaresForegroundServiceConfigChangesAndOptionalFeatures() throws Exception {
        Document manifest = parse(mainDir().resolve("AndroidManifest.xml"));

        Set<String> permissions = new HashSet<>();
        NodeList permissionNodes = manifest.getElementsByTagName("uses-permission");
        for (int i = 0; i < permissionNodes.getLength(); i++) {
            permissions.add(((Element) permissionNodes.item(i)).getAttributeNS(ANDROID, "name"));
        }
        assertTrue(permissions.contains("android.permission.RECORD_AUDIO"));
        assertTrue(permissions.contains("android.permission.CAMERA"));
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE"));
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"));
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE_CAMERA"));
        assertTrue("Android 16+ Live Updates need POST_PROMOTED_NOTIFICATIONS",
                permissions.contains("android.permission.POST_PROMOTED_NOTIFICATIONS"));

        Element microphone = findFeature(manifest, "android.hardware.microphone");
        Element camera = findFeature(manifest, "android.hardware.camera");
        assertNotNull("manifest must declare android.hardware.microphone optional", microphone);
        assertNotNull("manifest must declare android.hardware.camera optional", camera);
        assertEquals("false", microphone.getAttributeNS(ANDROID, "required"));
        assertEquals("false", camera.getAttributeNS(ANDROID, "required"));

        Element activity = findComponent(manifest, "activity", ".feature.groupcall.ui.GroupCallActivity");
        assertNotNull("GroupCallActivity must be declared", activity);
        assertEquals("false", activity.getAttributeNS(ANDROID, "exported"));
        assertEquals("singleTop", activity.getAttributeNS(ANDROID, "launchMode"));
        Set<String> configChanges = new HashSet<>(Arrays.asList(
                activity.getAttributeNS(ANDROID, "configChanges").split("\\|")));
        for (String change : new String[]{"orientation", "screenSize", "smallestScreenSize",
                "screenLayout", "keyboardHidden", "uiMode", "fontScale", "locale", "density"}) {
            assertTrue("GroupCallActivity configChanges missing " + change, configChanges.contains(change));
        }

        Element service = findComponent(manifest, "service",
                ".feature.groupcall.service.GroupCallForegroundService");
        assertNotNull("GroupCallForegroundService must be declared", service);
        assertEquals("false", service.getAttributeNS(ANDROID, "exported"));
        Set<String> types = new HashSet<>(Arrays.asList(
                service.getAttributeNS(ANDROID, "foregroundServiceType").split("\\|")));
        assertTrue(types.contains("microphone"));
        assertTrue(types.contains("camera"));
    }

    @Test
    public void activitySurvivesBackgroundAndKeepsWebViewSecurityBoundary() throws Exception {
        String source = readSource("com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        assertFalse("onStop must not tear down the call", source.contains("void onStop("));
        assertTrue(source.contains("GroupCallForegroundService.start(this, conversation.toString(), video)"));
        assertTrue(source.contains("GroupCallForegroundService.stop(this)"));
        assertTrue(source.contains("void onDestroy()"));
        assertTrue("process death must not auto-rejoin or auto-capture",
                source.contains("if (savedInstanceState != null)"));
        assertTrue(source.contains("ACTION_LEAVE_REQUEST"));
        assertTrue(source.contains("registerReceiver"));
        assertTrue(source.contains("RECEIVER_NOT_EXPORTED"));
        assertTrue(source.contains("void onNewIntent("));
        assertTrue(source.contains("default-src 'none'; script-src 'self'; style-src 'self';"));
        assertTrue(source.contains("media-src blob:"));
        assertTrue(source.contains("setAllowFileAccess(false)"));
        assertTrue(source.contains("setAllowContentAccess(false)"));
        assertTrue(source.contains("MIXED_CONTENT_NEVER_ALLOW"));
        assertTrue(source.contains("INDEX.equals(screen.getUrl())"));
        assertTrue(source.contains("\"appassets.androidplatform.net\".equals(origin.getAuthority())"));
        assertTrue(source.contains("shouldOverrideUrlLoading"));
        assertTrue("permission prompt must only open the room after grants",
                source.contains("allowed(MICROPHONE) && (!video || allowed(CAMERA))"));
    }

    @Test
    public void channelPreservesJoinStateMachineAndSessionBinding() throws Exception {
        String source = readSource("com/nexachat/feature/groupcall/service/GroupCallChannel.java");
        assertTrue(source.contains("enum JoinState { IDLE, JOINING, JOINED, FAILED }"));
        assertTrue(source.contains("STATUS_INVALID_RESPONSE"));
        assertTrue(source.contains("joinState = JoinState.FAILED"));
        assertTrue(source.contains("joinState = JoinState.JOINED"));
        assertTrue(source.contains("SessionBoundRequest.class, session"));
        assertTrue(source.contains("sessionId(result)"));
        assertTrue(source.contains("MAX_MESSAGE_CHARS = 150_000"));
        assertEquals(1, occurrences(source, "joinState = JoinState.JOINED;"));
        assertTrue("lease recovery probe must exist",
                source.contains("\"active\"") && source.contains(".addPathSegment(\"active\")"));
        assertTrue("channel must expose an effective-video listener",
                source.contains("interface VideoListener"));
        assertTrue(source.contains("videoListener.onVideoChanged(effectiveVideo)"));
    }

    @Test
    public void activityPropagatesEffectiveFallbackVideoToForegroundService() throws Exception {
        String activity = readSource("com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        int create = activity.indexOf("channel = new GroupCallChannel(");
        int listener = activity.indexOf("this::onEffectiveVideoChanged", create);
        assertTrue("channel must be constructed with the activity video listener",
                create >= 0 && listener > create && listener - create < 200);
        assertTrue(activity.contains("private void onEffectiveVideoChanged(boolean"));
        assertTrue("callback must hop to the main thread when needed",
                activity.contains("Looper.myLooper() != Looper.getMainLooper()"));
        assertTrue(activity.contains("runOnUiThread(() -> onEffectiveVideoChanged(nextVideo))"));
        assertTrue(activity.contains("if (isFinishing() || isDestroyed() || video == nextVideo) return;"));
        assertTrue(activity.contains("video = nextVideo;"));
        assertTrue("effective video must update the running foreground notification",
                activity.contains(
                        "GroupCallForegroundService.update(this, conversation.toString(), video)"));
        assertTrue(activity.contains("roomOpened && conversation != null"));
    }

    @Test
    public void activityDiagnosticsAreDebugGatedAndConsoleForwarded() throws Exception {
        String activity = readSource("com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        assertTrue(activity.contains("import com.nexachat.BuildConfig;"));
        assertTrue(activity.contains(
                "new GroupCallDiagnostics(BuildConfig.DEBUG)"));
        assertTrue(activity.contains("diagnostics.enableWebViewDebugging();"));
        assertTrue(activity.contains("onConsoleMessage(ConsoleMessage message)"));
        assertTrue(activity.contains("diagnostics.consoleLine("));
        assertTrue(activity.contains("if (line != null) GroupCallLog.d(line);"));
        int enable = activity.indexOf("diagnostics.enableWebViewDebugging();");
        int create = activity.indexOf("screen = new WebView(this);");
        assertTrue("remote debugging must be enabled before the WebView is created",
                enable > 0 && create > enable);

        String diagnostics = readSource("com/nexachat/feature/groupcall/model/GroupCallDiagnostics.java");
        int method = diagnostics.indexOf("void enableWebViewDebugging()");
        int gate = diagnostics.indexOf("if (!debug) return;", method);
        int call = diagnostics.indexOf("WebView.setWebContentsDebuggingEnabled(true);", method);
        assertTrue(method >= 0 && gate > method && call > gate);
        assertTrue("console formatting must be gated by debug",
                diagnostics.contains("if (!debug || message == null) return null;"));

        List<Path> sources;
        try (Stream<Path> walk = Files.walk(mainDir().resolve("java"))) {
            sources = walk.filter(path -> path.toString().endsWith(".java"))
                    .collect(Collectors.toList());
        }
        int callSites = 0;
        for (Path source : sources) {
            callSites += occurrences(Files.readString(source, StandardCharsets.UTF_8),
                    "setWebContentsDebuggingEnabled");
        }
        assertEquals("debug WebView inspection must have a single gated call site", 1, callSites);
    }

    @Test
    public void foregroundServiceAndNotificationKeepOngoingCallControls() throws Exception {
        String service = readSource("com/nexachat/feature/groupcall/service/GroupCallForegroundService.java");
        assertTrue(service.contains("extends Service"));
        assertTrue(service.contains("FOREGROUND_SERVICE_TYPE_MICROPHONE"));
        assertTrue(service.contains("FOREGROUND_SERVICE_TYPE_CAMERA"));
        assertTrue(service.contains("START_NOT_STICKY"));
        assertTrue(service.contains("STOP_FOREGROUND_REMOVE"));
        assertTrue(service.contains("Manifest.permission.RECORD_AUDIO"));
        assertTrue(service.contains("ContextCompat.startForegroundService"));
        assertTrue(service.contains("catch (RuntimeException"));
        assertTrue(service.contains("ACTION_LEAVE_REQUEST"));
        assertTrue(service.contains("GroupCallNotifications.clear(this)"));
        assertTrue(service.contains("ACTION_UPDATE"));
        assertTrue(service.contains("public static void update(Context context"));
        assertTrue(service.contains("GroupCallNotifications.buildOngoing(this, id, video)"));
        assertTrue(service.contains("NotificationManagerCompat.from(this)"));

        String notifications = readSource("com/nexachat/feature/groupcall/service/GroupCallNotifications.java");
        assertTrue(notifications.contains("CHANNEL_ID = \"group_calls_ongoing\""));
        assertTrue(notifications.contains("NOTIFICATION_ID = 4710"));
        assertTrue(notifications.contains("IMPORTANCE_LOW"));
        assertTrue(notifications.contains("setOngoing(true)"));
        assertTrue(notifications.contains("setOnlyAlertOnce(true)"));
        assertTrue(notifications.contains("setSilent(true)"));
        assertTrue(notifications.contains(
                "setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)"));
        assertTrue(notifications.contains("setRequestPromotedOngoing(true)"));
        assertTrue(notifications.contains("setShortCriticalText("));
        assertTrue(notifications.contains("R.string.group_call_notification_short_critical"));
        assertTrue(notifications.contains("GroupCallActivity.roomIntent(appContext, conversationId, video)"));
        assertTrue(notifications.contains("GroupCallForegroundService.ACTION_LEAVE"));
        assertTrue(notifications.contains("R.string.group_call_notification_leave"));
        assertTrue(notifications.contains("FLAG_IMMUTABLE"));

        for (String locale : new String[]{"values", "values-vi"}) {
            Path strings = mainDir().resolve("res").resolve(locale).resolve("strings_group_call.xml");
            String body = Files.readString(strings, StandardCharsets.UTF_8);
            for (String key : new String[]{"group_call_active_banner", "group_call_join_audio",
                    "group_call_join_video", "group_call_notification_channel",
                    "group_call_notification_title_audio", "group_call_notification_title_video",
                    "group_call_notification_text", "group_call_notification_leave",
                    "group_call_notification_short_critical"}) {
                assertTrue(locale + " missing " + key, body.contains("name=\"" + key + "\""));
            }
            Document stringsDoc = parse(mainDir().resolve("res").resolve(locale)
                    .resolve("strings_group_call.xml"));
            Element shortCritical = findStringElement(stringsDoc, "group_call_notification_short_critical");
            assertNotNull(locale + " short critical text", shortCritical);
            String shortCriticalText = shortCritical.getTextContent().trim();
            assertFalse(locale + " short critical text must not be empty",
                    shortCriticalText.isEmpty());
            assertTrue(locale + " short critical text must stay chip-sized (<= 7 chars)",
                    shortCriticalText.codePointCount(0, shortCriticalText.length()) <= 7);
        }
    }

    private static Element findStringElement(Document document, String name) {
        NodeList nodes = document.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttribute("name"))) return element;
        }
        return null;
    }

    private static Element findFeature(Document manifest, String name) {
        NodeList nodes = manifest.getElementsByTagName("uses-feature");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttributeNS(ANDROID, "name"))) return element;
        }
        return null;
    }

    private static Element findComponent(Document manifest, String tag, String name) {
        NodeList nodes = manifest.getElementsByTagName(tag);
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttributeNS(ANDROID, "name"))) return element;
        }
        return null;
    }

    private static Document parse(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder().parse(file.toFile());
        assertNotNull(document);
        return document;
    }

    private static Path mainDir() {
        for (Path candidate : new Path[]{
                Path.of("src/main"), Path.of("app/src/main"), Path.of("android/app/src/main")}) {
            if (Files.isRegularFile(candidate.resolve("AndroidManifest.xml"))) return candidate;
        }
        throw new AssertionError("Could not locate Android app src/main");
    }

    private static String readSource(String relative) throws Exception {
        Path file = mainDir().resolve("java").resolve(relative);
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        int from = 0;
        while ((from = source.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }
}
