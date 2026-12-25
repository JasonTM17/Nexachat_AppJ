package com.nexachat.feature.bot.owner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.feature.bot.owner.model.BotTabsLayoutPolicy;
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
 * Bot Manage tabs: fixed fill-width remains the normal-width look, while large
 * type on narrow windows switches to scrollable tabs so Commands/Delivery are
 * never ellipsized at 200% on 320dp.
 */
public final class BotTabsLayoutPolicyTest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void normalTypeOnPhonesKeepsFixedFillTabs() {
        assertFalse("411dp at 1.0x is the normal look", BotTabsLayoutPolicy.scrollable(411, 1.0f));
        assertFalse("360dp at 1.0x still fits three fixed tabs",
                BotTabsLayoutPolicy.scrollable(360, 1.0f));
        assertFalse("320dp at 1.0x fits three short fixed tabs",
                BotTabsLayoutPolicy.scrollable(320, 1.0f));
        assertFalse("wide tablets keep fixed tabs at large type",
                BotTabsLayoutPolicy.scrollable(640, 2.0f));
        assertFalse(BotTabsLayoutPolicy.scrollable(600, 2.0f));
    }

    @Test
    public void largeTypeOnNarrowWindowsSwitchesToScrollable() {
        assertTrue("audited case: 320dp at 200% must scroll instead of ellipsizing",
                BotTabsLayoutPolicy.scrollable(320, 2.0f));
        assertTrue(BotTabsLayoutPolicy.scrollable(411, 1.5f));
        assertTrue(BotTabsLayoutPolicy.scrollable(360, 1.3f));
        assertTrue(BotTabsLayoutPolicy.scrollable(480, 2.0f));
        assertFalse("411dp at 1.3x still gives each fixed tab >100dp of unscaled room",
                BotTabsLayoutPolicy.scrollable(411, 1.3f));
        assertFalse(BotTabsLayoutPolicy.scrollable(480, 1.5f));
    }

    @Test
    public void unknownWidthOnlyScrollsForClearlyLargeType() {
        assertFalse(BotTabsLayoutPolicy.scrollable(0, 1.0f));
        assertFalse(BotTabsLayoutPolicy.scrollable(-1, 1.3f));
        assertTrue(BotTabsLayoutPolicy.scrollable(0, 2.0f));
    }

    @Test
    public void fragmentUsesScrollableSafeDefaultAndWiresAdaptiveTabs() throws Exception {
        Document layout = parse("layout/fragment_bot_manage.xml");
        Element tabs = byId(layout, "botManageTabs");
        assertEquals("default XML starts scrollable so large type never ellipsizes before measurement",
                "scrollable", tabs.getAttributeNS(APP, "tabMode"));
        assertEquals("start", tabs.getAttributeNS(APP, "tabGravity"));

        String source = Files.readString(
                locateSource("feature/bot/owner/ui/BotManageFragment.java"),
                StandardCharsets.UTF_8);
        for (String required : List.of(
                "BotTabsLayoutPolicy.scrollable(",
                "TabLayout.MODE_SCROLLABLE",
                "TabLayout.MODE_FIXED",
                "TabLayout.GRAVITY_START",
                "TabLayout.GRAVITY_FILL",
                "applyAdaptiveTabMode(tabs, right - left)",
                "public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig)")) {
            assertTrue("BotManageFragment must wire adaptive tabs: missing " + required,
                    source.contains(required));
        }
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

    private static Path locateSource(String relative) {
        for (String base : new String[]{"src/main/java/com/nexachat/", "app/src/main/java/com/nexachat/"}) {
            Path candidate = Path.of(base + relative);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        throw new AssertionError("Missing source " + relative);
    }

    private static Element byId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (("@+id/" + id).equals(element.getAttributeNS(ANDROID, "id"))) return element;
        }
        throw new AssertionError("Missing @" + id);
    }
}
