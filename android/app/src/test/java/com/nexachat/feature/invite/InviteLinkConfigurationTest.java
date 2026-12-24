package com.nexachat.feature.invite;

import com.nexachat.BuildConfig;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.invite.model.InviteLinkParser;
/** Static checks for the default invite-link configuration, manifest merge, and host boundaries. */
public final class InviteLinkConfigurationTest {
    private static final String PREVIOUS_UNOWNED_HOST = "nexachat" + ".app";
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final String OWNED_RELEASE_HOST = "nexachat.io.vn";

    @Test
    public void productionSourcesDoNotClaimThePreviousUnownedDomain() throws IOException {
        File appRoot = appRoot();

        for (String sourceDirName : List.of("src/main", "src/release")) {
            File sourceDir = new File(appRoot, sourceDirName);
            if (!sourceDir.isDirectory()) {
                continue;
            }
            try (Stream<Path> files = Files.walk(sourceDir.toPath())) {
                files.filter(Files::isRegularFile)
                        .filter(InviteLinkConfigurationTest::isTextSource)
                        .forEach(path -> {
                    try {
                        String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                        assertFalse(path + " must not hard-code an unowned invite host",
                                source.contains(PREVIOUS_UNOWNED_HOST));
                    } catch (IOException error) {
                        throw new IllegalStateException("Could not read invite configuration source", error);
                    }
                });
            }
        }

        String nav = new String(Files.readAllBytes(
                new File(appRoot, "src/main/res/navigation/nav_main.xml").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(nav.contains("nexachat://join/{token}"));
        assertTrue(nav.contains("@string/invite_https_deep_link_pattern"));
        // Only the owned QR profile route uses a fixed HTTPS deepLink URI; invite deep links remain Gradle-supplied.
        String navWithoutOwnedQr = nav.replace("https://nexachat.io.vn/user/{qrUserId}", "");
        assertFalse("HTTPS deep links are supplied only by a configured Gradle value",
                navWithoutOwnedQr.contains("https://"));

        String gradle = new String(Files.readAllBytes(
                new File(appRoot, "build.gradle").toPath()), StandardCharsets.UTF_8);
        assertFalse(gradle.contains(PREVIOUS_UNOWNED_HOST));
        assertTrue(gradle.contains("providers.gradleProperty('inviteLinkHttpsHost').orElse('')"));
        assertTrue(gradle.contains("INVITE_LINK_HTTPS_HOST"));
    }

    @Test
    public void buildConfigHostControlsDefaultParsingAndShareOutput() {
        String host = BuildConfig.INVITE_LINK_HTTPS_HOST;
        String token = "A".repeat(43);

        if (host.isEmpty()) {
            assertTrue(InviteLinkParser.parse("nexachat://join/" + token).isPresent());
            assertTrue(InviteLinkParser.shareUrl(token).orElseThrow()
                    .startsWith("nexachat://join/"));
            assertFalse(InviteLinkParser.parse(
                    "https://invite.example.test/join/" + token).isPresent());
        } else {
            assertTrue(InviteLinkParser.parse(
                    "https://" + host + "/join/" + token).isPresent());
            assertTrue(InviteLinkParser.shareUrl(token).orElseThrow()
                    .startsWith("https://" + host + "/join/"));
            assertFalse(InviteLinkParser.parse(
                    "https://" + host + ".evil.test/join/" + token).isPresent());
        }
    }

    @Test
    public void mergedManifestAddsOnlyTheConfiguredHttpsInviteFilter() throws IOException {
        File mergedManifest = existingFile(
                new File(appRoot(), "build/intermediates/merged_manifest/directDebug/processDirectDebugMainManifest/AndroidManifest.xml"),
                new File(appRoot(), "build/intermediates/merged_manifest/playDebug/processPlayDebugMainManifest/AndroidManifest.xml"),
                new File(appRoot(), "build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml"));
        assertTrue("debug merged manifest must exist before unit tests", mergedManifest.isFile());
        String manifest = new String(Files.readAllBytes(mergedManifest.toPath()),
                StandardCharsets.UTF_8);
        String host = BuildConfig.INVITE_LINK_HTTPS_HOST;

        if (host.isEmpty()) {
            assertFalse("debug manifest must not enable HTTPS autoVerify links",
                    manifest.contains("android:autoVerify=\"true\""));
            assertFalse("debug manifest must not register HTTPS /join/ links",
                    manifest.contains("android:pathPrefix=\"/join/\""));
        } else {
            assertTrue(manifest.contains("android:autoVerify=\"true\""));
            assertTrue(manifest.contains("android:scheme=\"https\""));
            assertTrue(manifest.contains("android:host=\"" + host + "\""));
            assertTrue(manifest.contains("android:pathPrefix=\"/join/\""));
        }

        File generatedValues = existingFile(
                new File(appRoot(), "build/generated/res/resValues/direct/debug/values/gradleResValues.xml"),
                new File(appRoot(), "build/generated/res/resValues/play/debug/values/gradleResValues.xml"),
                new File(appRoot(), "build/generated/res/resValues/debug/values/gradleResValues.xml"));
        assertTrue("generated invite navigation pattern must exist", generatedValues.isFile());
        String valuesXml = new String(Files.readAllBytes(generatedValues.toPath()),
                StandardCharsets.UTF_8);
        Matcher uriPattern = Pattern.compile(
                "<string\\s+name=\"invite_https_deep_link_pattern\"[^>]*>(.*?)</string>")
                .matcher(valuesXml);
        assertTrue("Gradle must define the optional navigation pattern", uriPattern.find());
        String expectedUri = host.isEmpty()
                ? "nexachat://join/{token}"
                : "https://" + host + "/join/{token}";
        assertTrue("navigation pattern must match the BuildConfig host",
                expectedUri.equals(uriPattern.group(1).trim()));
    }

    @Test
    public void deepLinkUrisResolveNonEmptyForDebugLocalSmokeAndRelease() throws Exception {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("direct/debug", "nexachat://join/{token}");
        expected.put("play/debug", "nexachat://join/{token}");
        expected.put("direct/localSmoke", "nexachat://join/{token}");
        expected.put("play/localSmoke", "nexachat://join/{token}");
        expected.put("direct/release", "https://" + OWNED_RELEASE_HOST + "/join/{token}");
        expected.put("play/release", "https://" + OWNED_RELEASE_HOST + "/join/{token}");

        for (Map.Entry<String, String> variant : expected.entrySet()) {
            String generated = generatedInvitePattern(variant.getKey());
            assertFalse(variant.getKey() + " deep link pattern must not be empty",
                    generated.isEmpty());
            assertEquals(variant.getKey() + " deep link pattern", variant.getValue(), generated);
            if (!variant.getKey().endsWith("/release")) {
                assertFalse(variant.getKey() + " must not register an https invite pattern",
                        generated.startsWith("https:"));
            }
            for (String nav : navigationDocuments(variant.getKey())) {
                for (String uri : deepLinkUris(nav)) {
                    String resolved = resolveDeepLinkUri(uri, generated);
                    assertFalse(variant.getKey() + " deepLink app:uri resolves empty: " + uri,
                            resolved.trim().isEmpty());
                }
            }
        }

        File resValuesRoot = new File(appRoot(), "build/generated/res/resValues");
        assertTrue(resValuesRoot.isDirectory());
        try (Stream<Path> files = Files.walk(resValuesRoot.toPath())) {
            files.filter(path -> path.getFileName().toString().equals("gradleResValues.xml"))
                    .forEach(path -> assertGeneratedInvitePatternNonEmpty(path));
        }
    }

    @Test
    public void mergedReleaseManifestContainsVerifiedHttpsInviteFilterAndDebugHasNone() throws Exception {
        for (String flavor : List.of("direct", "play")) {
            String cap = Character.toUpperCase(flavor.charAt(0)) + flavor.substring(1);
            File releaseMergedFile = new File(appRoot(),
                    "build/intermediates/merged_manifest/" + flavor + "Release/process" + cap + "ReleaseMainManifest/AndroidManifest.xml");
            assertTrue(flavor + " release merged manifest must exist", releaseMergedFile.isFile());
            Document releaseDoc = parseXml(releaseMergedFile);

            Element releaseMainActivity = findMainActivity(releaseDoc);
            assertNotNull("MainActivity must be present in release manifest", releaseMainActivity);
            assertEquals("MainActivity must have exported=true", "true",
                    releaseMainActivity.getAttributeNS(ANDROID_NS, "exported"));

            List<Element> releaseIntentFilters = childElementsByTag(releaseMainActivity, "intent-filter");
            assertEquals("MainActivity in release must have 6 intent filters", 6, releaseIntentFilters.size());

            List<Element> httpsFilters = releaseIntentFilters.stream()
                    .filter(filter -> "true".equals(filter.getAttributeNS(ANDROID_NS, "autoVerify")))
                    .toList();
            assertEquals("release MainActivity must have invite, clip, and user App Links", 3, httpsFilters.size());
            var paths = new java.util.HashSet<String>();
            for (Element httpsFilter : httpsFilters) {
                List<Element> httpsData = childElementsByTag(httpsFilter, "data");
                assertEquals("each HTTPS filter must have exactly one data element", 1, httpsData.size());
                Element data = httpsData.get(0);
                assertEquals("https", data.getAttributeNS(ANDROID_NS, "scheme"));
                String path = data.getAttributeNS(ANDROID_NS, "pathPrefix");
                assertEquals("/join/".equals(path) ? OWNED_RELEASE_HOST : "nexachat.io.vn",
                        data.getAttributeNS(ANDROID_NS, "host"));
                paths.add(path);
            }
            assertEquals(java.util.Set.of("/join/", "/social/clip/", "/user/"), paths);

            // No other activity or undeclared path can accept HTTPS in this APK (only /join/, /social/clip/, and QR /user).
            NodeList allReleaseData = releaseDoc.getElementsByTagName("data");
            int totalHttpsDataCount = 0;
            for (int i = 0; i < allReleaseData.getLength(); i++) {
                Element d = (Element) allReleaseData.item(i);
                if ("https".equals(d.getAttributeNS(ANDROID_NS, "scheme"))) {
                    totalHttpsDataCount++;
                    String prefix = d.getAttributeNS(ANDROID_NS, "pathPrefix");
                    assertTrue("unexpected https pathPrefix " + prefix,
                            paths.contains(prefix) || "/user/".equals(prefix));
                }
            }
            assertEquals("release manifest must have exactly three https data elements", 3, totalHttpsDataCount);

            File releaseValues = existingFile(
                    new File(appRoot(), "build/generated/res/resValues/" + flavor + "/release/values/gradleResValues.xml"),
                    new File(appRoot(), "build/generated/res/resValues/" + flavor + "Release/values/gradleResValues.xml"));
            assertTrue("release gradleResValues.xml must exist", releaseValues.isFile());
            String releaseValuesXml = new String(Files.readAllBytes(releaseValues.toPath()),
                    StandardCharsets.UTF_8);
            assertTrue(releaseValuesXml.contains(
                    "<string name=\"invite_https_deep_link_pattern\" translatable=\"false\">https://"
                            + OWNED_RELEASE_HOST + "/join/{token}</string>"));

            // Now verify debug merged manifest has NO https autoVerify or /join/ https filter
            File debugMergedFile = new File(appRoot(),
                    "build/intermediates/merged_manifest/" + flavor + "Debug/process" + cap + "DebugMainManifest/AndroidManifest.xml");
            assertTrue(flavor + " debug merged manifest must exist", debugMergedFile.isFile());
            Document debugDoc = parseXml(debugMergedFile);

            Element debugMainActivity = findMainActivity(debugDoc);
            assertNotNull("MainActivity must be present in debug manifest", debugMainActivity);
            assertEquals("MainActivity must have exported=true", "true",
                    debugMainActivity.getAttributeNS(ANDROID_NS, "exported"));

            List<Element> debugIntentFilters = childElementsByTag(debugMainActivity, "intent-filter");
            for (Element filter : debugIntentFilters) {
                assertFalse("debug intent filters must not have autoVerify",
                        "true".equals(filter.getAttributeNS(ANDROID_NS, "autoVerify")));
            }

            NodeList allDebugData = debugDoc.getElementsByTagName("data");
            for (int i = 0; i < allDebugData.getLength(); i++) {
                Element d = (Element) allDebugData.item(i);
                if ("https".equals(d.getAttributeNS(ANDROID_NS, "scheme"))) {
                    assertEquals("debug manifest may only declare static owned QR /user/ route",
                            "/user/", d.getAttributeNS(ANDROID_NS, "pathPrefix"));
                }
            }
        }
    }

    private static File existingFile(File... candidates) {
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        return candidates[0];
    }

    private static void assertGeneratedInvitePatternNonEmpty(Path path) {
        try {
            String valuesXml = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            Matcher uriPattern = Pattern.compile(
                    "<string\\s+name=\"invite_https_deep_link_pattern\"[^>]*>(.*?)</string>",
                    Pattern.DOTALL).matcher(valuesXml);
            if (!uriPattern.find()) {
                return;
            }
            assertFalse(path + " invite deep link pattern must not be empty",
                    uriPattern.group(1).trim().isEmpty());
        } catch (IOException error) {
            throw new IllegalStateException("Could not read " + path, error);
        }
    }

    private static String generatedInvitePattern(String variant) throws IOException {
        File generatedValues = new File(appRoot(),
                "build/generated/res/resValues/" + variant + "/values/gradleResValues.xml");
        assertTrue(variant + " gradleResValues.xml must exist", generatedValues.isFile());
        String valuesXml = new String(Files.readAllBytes(generatedValues.toPath()),
                StandardCharsets.UTF_8);
        Matcher uriPattern = Pattern.compile(
                "<string\\s+name=\"invite_https_deep_link_pattern\"[^>]*>(.*?)</string>",
                Pattern.DOTALL).matcher(valuesXml);
        assertTrue(variant + " must define invite_https_deep_link_pattern", uriPattern.find());
        return uriPattern.group(1).trim();
    }

    private static List<String> navigationDocuments(String variant) throws IOException {
        List<String> documents = new ArrayList<>();
        File mainDir = new File(appRoot(), "src/main/res/navigation");
        File variantDir = new File(appRoot(), "src/" + variant + "/res/navigation");
        List<String> overridden = new ArrayList<>();
        if (variantDir.isDirectory()) {
            File[] files = variantDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.getName().endsWith(".xml")) {
                        overridden.add(file.getName());
                        documents.add(new String(Files.readAllBytes(file.toPath()),
                                StandardCharsets.UTF_8));
                    }
                }
            }
        }
        File[] mainFiles = mainDir.listFiles();
        if (mainFiles != null) {
            for (File file : mainFiles) {
                if (file.getName().endsWith(".xml") && !overridden.contains(file.getName())) {
                    documents.add(new String(Files.readAllBytes(file.toPath()),
                            StandardCharsets.UTF_8));
                }
            }
        }
        assertFalse(variant + " must have a navigation graph", documents.isEmpty());
        return documents;
    }

    private static List<String> deepLinkUris(String nav) {
        List<String> uris = new ArrayList<>();
        Matcher matcher = Pattern.compile("<deepLink\\b[^>]*\\bapp:uri=\"([^\"]*)\"")
                .matcher(nav);
        while (matcher.find()) {
            uris.add(matcher.group(1));
        }
        assertFalse("navigation graph must declare a deep link", uris.isEmpty());
        return uris;
    }

    private static String resolveDeepLinkUri(String raw, String generatedPattern) throws Exception {
        if ("@string/invite_https_deep_link_pattern".equals(raw)) {
            return generatedPattern;
        }
        if ("@string/clip_https_deep_link_pattern".equals(raw)) {
            File values = new File(appRoot(), "src/main/res/values/strings_short_video.xml");
            NodeList patterns = parseXml(values).getElementsByTagName("string");
            for (int i = 0; i < patterns.getLength(); i++) {
                Element item = (Element) patterns.item(i);
                if ("clip_https_deep_link_pattern".equals(item.getAttribute("name"))) {
                    assertEquals("false", item.getAttribute("translatable"));
                    String pattern = item.getTextContent().trim();
                    assertEquals("https://nexachat.io.vn/social/clip/{clipPostId}", pattern);
                    return pattern;
                }
            }
            throw new AssertionError("The canonical clip deep link resource is missing");
        }
        if (raw.startsWith("@string/")) {
            throw new AssertionError("Unrecognized deep link resource: " + raw);
        }
        return raw;
    }

    private static Document parseXml(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static Element findMainActivity(Document doc) {
        NodeList activities = doc.getElementsByTagName("activity");
        for (int i = 0; i < activities.getLength(); i++) {
            Element activity = (Element) activities.item(i);
            String name = activity.getAttributeNS(ANDROID_NS, "name");
            if ("com.nexachat.MainActivity".equals(name) || ".MainActivity".equals(name)) {
                return activity;
            }
        }
        return null;
    }

    private static List<Element> childElementsByTag(Element parent, String tagName) {
        List<Element> elements = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && tagName.equals(el.getTagName())) {
                elements.add(el);
            }
        }
        return elements;
    }

    private static File appRoot() {
        File[] candidates = {
                new File("."),
                new File("app"),
                new File("android/app"),
                new File("../app")
        };
        for (File candidate : candidates) {
            if (new File(candidate, "src/main/AndroidManifest.xml").isFile()
                    && new File(candidate, "build.gradle").isFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not locate android/app from "
                + new File(".").getAbsolutePath());
    }

    private static boolean isTextSource(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".java") || name.endsWith(".xml")
                || name.endsWith(".json") || name.endsWith(".properties");
    }
}
