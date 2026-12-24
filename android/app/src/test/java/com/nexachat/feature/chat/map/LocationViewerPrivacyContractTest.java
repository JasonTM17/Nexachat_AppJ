package com.nexachat.feature.chat.map;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.Test;
/**
 * The E2EE map boundary is enforced in Android views: the viewer must disable
 * MapView network tile loading and interaction when hidden, and the live
 * viewer must receive the conversation's E2EE state from ChatFragment.
 */
public final class LocationViewerPrivacyContractTest {

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android/app").resolve(source);
        }
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }

    @Test
    public void encryptedViewerDisablesMapNetworkAndInteraction() throws Exception {
        String viewer = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationViewerDialog.java");
        assertTrue("encrypted viewer must disable MapView network data connection",
                viewer.contains("binding.viewerMap.setUseDataConnection(false)"));
        assertTrue("encrypted viewer must disable map touch controls",
                viewer.contains("binding.viewerMap.setMultiTouchControls(false)"));
        assertTrue("encrypted viewer must disable map clicks",
                viewer.contains("binding.viewerMap.setClickable(false)"));
        assertTrue("map centering must be gated by mapEnabled",
                viewer.contains("if (mapEnabled && !centeredOnLive)"));
        assertTrue("map resume lifecycle must be gated by mapEnabled",
                viewer.contains("if (binding != null && mapEnabled)"));
    }

    @Test
    public void liveViewerCarriesConversationE2eeState() throws Exception {
        String viewer = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationViewerDialog.java");
        assertTrue("live instance must accept and store the E2EE flag",
                Pattern.compile("newLiveInstance\\([^)]*boolean endToEndEncrypted",
                        Pattern.DOTALL).matcher(viewer).find());
        assertTrue("live instance must persist the E2EE flag in arguments",
                viewer.contains("args.putBoolean(ARG_E2EE, endToEndEncrypted)"));
        String chat = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(chat.contains("liveLocationSender, liveLocationTracker, conversationId, () -> state"));
        assertTrue(chat.contains("location.observeLiveLocationBanner()"));
        String controller = read("src/main/java/com/nexachat/feature/chat/service/ChatLocationController.java");
        assertTrue(controller.contains("ChatViewModel.UiState state = currentState.get();"));
        assertTrue("ChatFragment must pass state.isE2eeEnabled() to the live viewer",
                Pattern.compile("newLiveInstance\\([^)]*state\\.isE2eeEnabled\\(\\)",
                        Pattern.DOTALL).matcher(controller).find());
    }
}
