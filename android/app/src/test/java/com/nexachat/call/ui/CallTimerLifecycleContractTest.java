package com.nexachat.call.ui;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/**
 * The in-call duration ticker only drives this activity's views, so a stopped
 * call screen (screen off or app backgrounded during an active call) must not
 * keep posting once-per-second UI updates. Returning to the foreground re-arms
 * it from the session's answeredAtMs so the displayed duration stays correct.
 */
public final class CallTimerLifecycleContractTest {

    @Test
    public void stoppedCallScreenStopsTickingAndResumesFromSessionTime() throws Exception {
        String source = read("CallActivity.java");
        String onStop = methodBody(source, "protected void onStop()");
        assertTrue("leaving the foreground cancels the duration tick",
                onStop.contains("mainHandler.removeCallbacks(timerTick);"));
        String onStart = methodBody(source, "protected void onStart()");
        assertTrue("returning to the foreground re-renders the session, re-arming the tick",
                onStart.contains("render(currentSession);"));
        int lastRender = onStart.lastIndexOf("render(currentSession);");
        int registerListener = onStart.indexOf("callManager.addListener(listener);");
        assertTrue("the re-arming render runs after the call listener is registered",
                registerListener >= 0 && lastRender > registerListener);

        String render = methodBody(source, "private void render(CallSession session)");
        assertTrue("only an active call posts the next tick",
                render.contains("if (showDuration && active) mainHandler.postDelayed(timerTick, 1000L);"));
        String tick = source.substring(source.indexOf("private final Runnable timerTick"));
        assertTrue("the ticker stops itself when the call is no longer active",
                tick.contains("if (currentSession != null && currentSession.getState() == CallState.ACTIVE)"));
        assertTrue("teardown also removes the ticker",
                methodBody(source, "protected void onDestroy()")
                        .contains("mainHandler.removeCallbacks(timerTick);"));
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue("missing method " + signature, start >= 0);
        int brace = source.indexOf('{', start);
        assertTrue("missing method body for " + signature, brace >= 0);
        int depth = 0;
        for (int index = brace; index < source.length(); index++) {
            char c = source.charAt(index);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(start, index + 1);
                }
            }
        }
        throw new AssertionError("Unbalanced body for " + signature);
    }

    private static String read(String file) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/call/ui", file),
                Path.of("android/app/src/main/java/com/nexachat/call/ui", file),
                Path.of("app/src/main/java/com/nexachat/call/ui", file)}) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + file);
    }
}
