package com.nexachat.feature.groupcall;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/**
 * Layout, lifecycle and wiring contracts for the group-call ANR fix: a
 * lightweight loading screen draws first, the room WebView opens only after
 * first frame and window focus settle, and a one-shot locked-down warmup runs
 * outside the call.
 */
public final class GroupCallActivityLoadingContractTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void loadingLayoutIsLightweightAccessibleAndLocalized() throws Exception {
        Document layout = parse(resDir().resolve("layout").resolve("activity_group_call_loading.xml"));
        Element root = findById(layout, "groupCallLoading");
        assertNotNull(root);
        assertEquals("match_parent", root.getAttributeNS(ANDROID, "layout_width"));
        assertEquals("match_parent", root.getAttributeNS(ANDROID, "layout_height"));

        Element progress = findById(layout, "groupCallLoadingProgress");
        assertNotNull(progress);
        assertTrue(progress.getTagName().endsWith("CircularProgressIndicator"));
        assertEquals("@string/loading_status", progress.getAttributeNS(ANDROID, "contentDescription"));
        assertEquals("true", progress.getAttributeNS(ANDROID, "indeterminate"));

        Element text = findById(layout, "groupCallLoadingText");
        assertNotNull(text);
        assertEquals("@string/group_call_loading", text.getAttributeNS(ANDROID, "text"));
        assertEquals("polite", text.getAttributeNS(ANDROID, "accessibilityLiveRegion"));

        String raw = read(resDir().resolve("layout").resolve("activity_group_call_loading.xml"));
        assertFalse("loading screen must not embed a WebView", raw.contains("WebView"));

        Document en = parse(resDir().resolve("values").resolve("strings_group_call.xml"));
        Document vi = parse(resDir().resolve("values-vi").resolve("strings_group_call.xml"));
        String enValue = findString(en, "group_call_loading");
        String viValue = findString(vi, "group_call_loading");
        assertNotNull("English loading copy", enValue);
        assertNotNull("Vietnamese loading copy", viValue);
        assertFalse("loading copy must be translated", enValue.equals(viValue));
    }

    @Test
    public void activityShowsLoadingFirstAndDefersWebViewUntilFocusSettles() throws Exception {
        String source = readSource("com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        int loading = source.indexOf("showLoading();");
        int receiver = source.indexOf("registerLeaveReceiver();");
        assertTrue("onCreate must show the loading screen before observers/permission flow",
                loading > 0 && receiver > loading);
        assertTrue(source.contains("setContentView(R.layout.activity_group_call_loading);"));
        assertTrue(source.contains("GroupCallWebViewWarmup.cancelPendingForActivity();"));
        assertTrue("first frame must be observed before opening the room",
                source.contains("addOnDrawListener") && source.contains("firstFrameDrawn = true;"));
        assertTrue("draw listener must be removed after dispatch, never inside onDraw (API 36 throws)",
                source.contains("root.post(() ->") && source.contains("removeOnDrawListener(this);"));
        assertTrue("window focus must gate room opening",
                source.contains("void onWindowFocusChanged(boolean hasFocus)")
                        && source.contains("windowFocused = hasFocus;"));
        assertTrue(source.contains("ROOM_FOCUS_FALLBACK_MS"));
        assertTrue(source.contains("mainHandler.postDelayed(roomFocusFallback, ROOM_FOCUS_FALLBACK_MS);"));
        assertTrue("unfocused windows must still open after the bounded fallback",
                source.contains("roomFocusFallbackElapsed = true;"));

        assertTrue("snapshot path must request the room, not open it synchronously",
                source.contains("allowed(MICROPHONE) && (!video || allowed(CAMERA))) requestOpenRoom();"));
        assertTrue(source.contains("case OPEN_ROOM -> requestOpenRoom();"));
        assertFalse("no caller may still open the room synchronously",
                Pattern.compile("(?<![A-Za-z])openRoom\\(\\)").matcher(source).find());
        assertTrue(source.contains("mainHandler.post(openRoomRunnable);"));
        assertTrue(source.contains("mainHandler.removeCallbacks(startupTimeoutRunnable);")
                && source.contains("mainHandler.postDelayed(startupTimeoutRunnable, 12_000);"));
        assertTrue(source.contains("origin == null || !INDEX.equals(screen.getUrl())"));
        assertTrue(source.contains("private void openRoomNow()"));
        assertTrue("destroy must cancel pending open/fallback callbacks",
                source.contains("mainHandler.removeCallbacks(roomFocusFallback);")
                        && source.contains("mainHandler.removeCallbacks(openRoomRunnable);")
                        && source.contains("mainHandler.removeCallbacks(startupTimeoutRunnable);"));

        int debug = source.indexOf("diagnostics.enableWebViewDebugging();");
        int warmCancel = source.indexOf("GroupCallWebViewWarmup.cancelPendingForRoom();");
        int create = source.indexOf("screen = new WebView(this);");
        int frameSwap = source.indexOf("setContentView(frame);", create);
        assertTrue("remote debugging stays enabled before WebView creation", debug > 0 && create > debug);
        assertTrue("pending warmup must be cancelled before the room WebView exists",
                warmCancel > debug && warmCancel < create);
        assertTrue("loading screen must stay attached while the WebView is created",
                frameSwap > create);
        assertTrue("WebView creation failure must fail cleanly instead of crashing",
                source.contains("catch (RuntimeException failure)") && source.contains("webview create failed"));
    }

    @Test
    public void warmupHelperIsLockedDownBestEffortAndNeverNavigates() throws Exception {
        String source = readSource("com/nexachat/feature/groupcall/model/GroupCallWebViewWarmup.java");
        assertTrue(source.contains("IDLE_DELAY_MS = 2_500L"));
        assertTrue(source.contains("settings.setAllowFileAccess(false);"));
        assertTrue(source.contains("settings.setAllowContentAccess(false);"));
        assertTrue(source.contains("settings.setJavaScriptEnabled(false);"));
        assertTrue(source.contains("settings.setCacheMode(WebSettings.LOAD_NO_CACHE);"));
        assertFalse("OPS-01: warming must never destroy the last WebView; Chromium's "
                        + "onLastWebViewDestroyed unregisters its network callback through a "
                        + "main-thread binder call that can time out JobService and ANR",
                source.contains(".destroy()"));
        assertTrue("the warmed view must stay parked for the process lifetime",
                source.contains("parkedView = webView;"));
        assertTrue("warmup failures must never crash the app", source.contains("catch (Throwable failure)"));
        assertFalse(source.contains("loadUrl("));
        assertFalse(source.contains("loadData("));
        assertFalse(source.contains("addJavascriptInterface("));
        assertFalse("warmup must not add a second debugging call site",
                source.contains("setWebContentsDebuggingEnabled"));
        assertTrue("throwaway WebView must use the application context",
                source.contains("context.getApplicationContext()"));
        assertTrue("warmup must be posted on the main thread",
                source.contains("Looper.myLooper() != main")
                        && source.contains("handler.postDelayed(WARM_RUNNABLE, IDLE_DELAY_MS);")
                        && source.contains("handler.post(WARM_RUNNABLE);"));

        String state = readSource("com/nexachat/feature/groupcall/model/GroupCallWarmupState.java");
        assertTrue(state.contains("enum Phase { IDLE, SCHEDULED, DONE }"));
        assertTrue(state.contains("boolean beginRun()"));
        assertTrue(state.contains("boolean cancelForRoom()"));
    }

    @Test
    public void hostSchedulesWarmupAfterFirstFrameAndDefersToBackground() throws Exception {
        String host = readSource("com/nexachat/core/ui/activity/NexaHostActivity.java");
        int content = host.indexOf("setContentView(R.layout.activity_nexa_host);");
        int schedule = host.indexOf("scheduleGroupCallWarmup();", content);
        assertTrue("warmup scheduling must be wired into host creation", content > 0 && schedule > content);
        assertTrue(host.contains("addOnDrawListener") && host.contains("hostFirstFrameDrawn = true;"));
        assertTrue("host draw listener must be removed after dispatch, never inside onDraw (API 36 throws)",
                host.contains("decor.post(() ->") && host.contains("removeOnDrawListener(this);"));
        assertTrue(host.contains("GroupCallWebViewWarmup.scheduleAfterFirstFrame(getApplicationContext());"));
        assertTrue("touch interaction must postpone the idle warmup",
                host.contains("public boolean dispatchTouchEvent(MotionEvent event)")
                        && host.contains("GroupCallWebViewWarmup.noteUserInteraction();"));
        assertTrue("key interaction must postpone the idle warmup",
                host.contains("public boolean dispatchKeyEvent(KeyEvent event)"));
        int resume = host.indexOf("protected void onResume()");
        int resumeSchedule = host.indexOf(
                "GroupCallWebViewWarmup.scheduleAfterFirstFrame(getApplicationContext());", resume);
        assertTrue("host resume must re-arm a warmup cancelled by the call screen",
                resume > 0 && resumeSchedule > resume);

        String app = readSource("com/nexachat/NexaChatApp.java");
        int stop = app.indexOf("public void onStop(");
        int warm = app.indexOf("GroupCallWebViewWarmup.warmInBackground(NexaChatApp.this);", stop);
        int config = app.indexOf("public void onConfigurationChanged(", stop);
        assertTrue("app background must trigger the pending warmup",
                stop > 0 && warm > stop && (config < 0 || warm < config));
        int observer = app.indexOf("ProcessLifecycleOwner.get()");
        assertTrue("warmup must run from the lifecycle observer, not eagerly in Application.onCreate",
                observer > 0 && warm > observer);
        assertEquals("single background warmup call site",
                1, occurrences(app, "GroupCallWebViewWarmup.warmInBackground("));
        assertFalse("Application must not schedule warmup on its own",
                app.contains("GroupCallWebViewWarmup.scheduleAfterFirstFrame("));
    }

    @Test
    public void groupCallPackagesAndServesSharedE2eeModuleAsset() throws Exception {
        String source = readSource("com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        assertTrue("exact URL allowlist must include call-e2ee.js",
                source.contains("(PATH + \"call-e2ee.js\").equals(url)"));
        assertTrue(source.contains("(PATH + \"group-call.js\").equals(url)"));
        assertTrue(source.contains("(PATH + \"group-call.css\").equals(url)"));
        assertTrue("JS assets are served as text/javascript",
                source.contains("url.endsWith(\".js\") ? \"text/javascript\" : \"text/css\""));
        assertFalse("only exact group-call filenames may be served",
                source.contains("url.startsWith(PATH)") || source.contains("PATH + request"));
        int intercept = source.indexOf("shouldInterceptRequest(WebView view");
        int allowList = source.indexOf("(PATH + \"call-e2ee.js\").equals(url)", intercept);
        int forbidden = source.indexOf("403", allowList);
        assertTrue("call-e2ee.js allowlist entry must sit inside the interceptor before the 403 fallback",
                intercept > 0 && allowList > intercept && forbidden > allowList);

        String build = readBuildGradle();
        int sync = build.indexOf("syncGroupCallAssets");
        int into = build.indexOf("generated/groupCallAssets", sync);
        assertTrue("syncGroupCallAssets task must exist", sync > 0 && into > sync);
        String block = build.substring(sync, into);
        for (String asset : new String[]{"group-call.js", "group-call.css", "call-e2ee.js"}) {
            assertTrue("syncGroupCallAssets must package " + asset, block.contains("'" + asset + "'"));
        }

        // The generated directory is produced by Gradle's preBuild sync; direct
        // IDE/JUnit runs may not have run it, so verify its contents only when
        // present and always verify the source assets exist.
        Path generated = generatedGroupCallAssetsDir();
        if (Files.isDirectory(generated)) {
            Set<String> names = new HashSet<>();
            try (Stream<Path> files = Files.list(generated)) {
                files.filter(Files::isRegularFile).forEach(path -> names.add(path.getFileName().toString()));
            }
            for (String asset : new String[]{"group-call.js", "group-call.css", "call-e2ee.js"}) {
                assertTrue("packaged group-call assets must include " + asset, names.contains(asset));
                assertTrue(asset + " must be packaged non-empty", Files.size(generated.resolve(asset)) > 0);
            }
        }
        Path siteSocial = Path.of("..", "site", "social");
        if (Files.isDirectory(siteSocial)) {
            for (String asset : new String[]{"group-call.js", "group-call.css", "call-e2ee.js"}) {
                assertTrue("source asset missing: " + asset, Files.size(siteSocial.resolve(asset)) > 0);
            }
        }
    }

    private static String readBuildGradle() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("build.gradle"), Path.of("app/build.gradle"),
                Path.of("android/app/build.gradle")}) {
            if (Files.isRegularFile(candidate)) return Files.readString(candidate, StandardCharsets.UTF_8);
        }
        throw new AssertionError("Could not locate android app build.gradle");
    }

    private static Path generatedGroupCallAssetsDir() {
        for (Path candidate : new Path[]{
                Path.of("build", "generated", "groupCallAssets"),
                Path.of("app", "build", "generated", "groupCallAssets"),
                Path.of("android", "app", "build", "generated", "groupCallAssets")}) {
            if (Files.isDirectory(candidate)) return candidate;
        }
        return Path.of("build", "generated", "groupCallAssets");
    }

    private static Path resDir() {
        for (Path candidate : new Path[]{
                Path.of("src/main/res"), Path.of("app/src/main/res"),
                Path.of("android/app/src/main/res")}) {
            if (Files.isDirectory(candidate)) return candidate;
        }
        throw new AssertionError("Could not locate res directory");
    }

    private static String readSource(String relative) throws Exception {
        for (Path prefix : new Path[]{
                Path.of("src/main/java"), Path.of("app/src/main/java"),
                Path.of("android/app/src/main/java")}) {
            Path file = prefix.resolve(relative);
            if (Files.isRegularFile(file)) {
                return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing source " + relative);
    }

    private static String read(Path file) throws Exception {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static Document parse(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file.toFile());
    }

    private static Element findById(Document document, String id) {
        NodeList nodes = document.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String value = element.getAttributeNS(ANDROID, "id");
            if (value.endsWith("/" + id)) return element;
        }
        return null;
    }

    private static String findString(Document document, String name) {
        NodeList nodes = document.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (name.equals(element.getAttribute("name"))) return element.getTextContent();
        }
        return null;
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
