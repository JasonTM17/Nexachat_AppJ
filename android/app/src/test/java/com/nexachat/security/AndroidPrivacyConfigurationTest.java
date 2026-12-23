package com.nexachat.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Static contract tests for manifest backup and network privacy boundaries. */
public final class AndroidPrivacyConfigurationTest {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final List<String> APP_DATA_DOMAINS = List.of(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref");

    @Test
    public void manifestWiresLegacyAndModernBackupRules() throws Exception {
        Element application = applicationElement();

        assertEquals("false", application.getAttributeNS(ANDROID_NS, "allowBackup"));
        assertEquals("@xml/backup_rules",
                application.getAttributeNS(ANDROID_NS, "fullBackupContent"));
        assertEquals("@xml/data_extraction_rules",
                application.getAttributeNS(ANDROID_NS, "dataExtractionRules"));
    }

    @Test
    public void legacyBackupRulesExcludePrivateStorage() throws Exception {
        Document rules = parse(requiredFile(
                "res/xml/backup_rules.xml", new File(appSourceRoot(), "res/xml/backup_rules.xml")));

        assertEquals("full-backup-content", rules.getDocumentElement().getTagName());
        assertEveryPrivateDomainExcluded(rules.getDocumentElement());
    }

    @Test
    public void cloudAndDeviceTransferRulesExcludePrivateStorage() throws Exception {
        Document rules = parse(requiredFile(
                "res/xml/data_extraction_rules.xml",
                new File(appSourceRoot(), "res/xml/data_extraction_rules.xml")));
        Element root = rules.getDocumentElement();
        assertEquals("data-extraction-rules", root.getTagName());

        Element cloudBackup = (Element) root.getElementsByTagName("cloud-backup").item(0);
        Element deviceTransfer = (Element) root.getElementsByTagName("device-transfer").item(0);
        assertNotNull("cloud backup rules must be explicit", cloudBackup);
        assertNotNull("device-to-device transfer rules must be explicit", deviceTransfer);
        assertEveryPrivateDomainExcluded(cloudBackup);
        assertEveryPrivateDomainExcluded(deviceTransfer);
    }

    @Test
    public void releaseNetworkConfigDisablesCleartextAndTrustsOnlySystemCertificates()
            throws Exception {
        Element application = applicationElement();
        assertEquals("@xml/network_security_config",
                application.getAttributeNS(ANDROID_NS, "networkSecurityConfig"));

        Document network = parse(requiredFile(
                "res/xml/network_security_config.xml",
                new File(appSourceRoot(), "res/xml/network_security_config.xml")));
        Element base = (Element) network.getDocumentElement()
                .getElementsByTagName("base-config").item(0);
        assertNotNull("release must define a base network policy", base);
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"));

        NodeList anchors = base.getElementsByTagName("trust-anchors");
        assertEquals("release trust anchors must be explicit", 1, anchors.getLength());
        NodeList certificates = ((Element) anchors.item(0)).getElementsByTagName("certificates");
        assertEquals("only the platform system CA store is trusted", 1, certificates.getLength());
        assertEquals("system", ((Element) certificates.item(0)).getAttribute("src"));
    }

    @Test
    public void cleartextOverrideExistsOnlyInDebugResources() throws Exception {
        File debugConfig = requiredFile("debug/res/xml/network_security_config.xml",
                new File(appSourceRoot().getParentFile(),
                        "debug/res/xml/network_security_config.xml"));
        Document network = parse(debugConfig);
        Element base = (Element) network.getDocumentElement()
                .getElementsByTagName("base-config").item(0);
        assertNotNull(base);
        assertEquals("true", base.getAttribute("cleartextTrafficPermitted"));
        assertTrue("debug override stays in the debug source set",
                debugConfig.getPath().contains("debug" + File.separator + "res"));
    }

    @Test
    public void localSmokeNetworkConfigPermitsCleartextOutsideRelease() throws Exception {
        File localSmokeConfig = requiredFile(
                "localSmoke/res/xml/network_security_config.xml",
                new File(appSourceRoot().getParentFile(),
                        "localSmoke/res/xml/network_security_config.xml"));
        Document network = parse(localSmokeConfig);
        Element base = (Element) network.getDocumentElement()
                .getElementsByTagName("base-config").item(0);
        assertNotNull("localSmoke must define a base network policy", base);
        assertEquals("true", base.getAttribute("cleartextTrafficPermitted"));
        assertFalse("localSmoke must not add a release hostname exemption",
                network.getDocumentElement().getElementsByTagName("domain-config").getLength() > 0
                        && new String(java.nio.file.Files.readAllBytes(localSmokeConfig.toPath()))
                                .contains("nexachat.io.vn"));
        assertTrue("localSmoke override stays out of the release source set",
                localSmokeConfig.getPath().contains("localSmoke" + File.separator + "res"));
    }

    @Test
    public void manifestComponentsAreExplicitAndOnlySafeInviteDeepLinkIsDeclared()
            throws Exception {
        Element application = applicationElement();
        String[] componentTags = {"activity", "service", "receiver", "provider"};
        int exportedCount = 0;
        for (String tag : componentTags) {
            NodeList components = application.getElementsByTagName(tag);
            for (int i = 0; i < components.getLength(); i++) {
                Element component = (Element) components.item(i);
                String name = component.getAttributeNS(ANDROID_NS, "name");
                String exported = component.getAttributeNS(ANDROID_NS, "exported");
                assertTrue(tag + " must declare android:exported: " + name,
                        "true".equals(exported) || "false".equals(exported));
                if ("true".equals(exported)) {
                    exportedCount++;
                    assertEquals("only the launcher activity is externally reachable",
                            ".MainActivity", name);
                }
            }
        }
        assertEquals(1, exportedCount);

        int viewFilterCount = 0;
        NodeList filters = application.getElementsByTagName("intent-filter");
        for (int i = 0; i < filters.getLength(); i++) {
            Element filter = (Element) filters.item(i);
            NodeList filterActions = filter.getElementsByTagName("action");
            boolean handlesView = false;
            for (int j = 0; j < filterActions.getLength(); j++) {
                Element action = (Element) filterActions.item(j);
                handlesView |= "android.intent.action.VIEW".equals(
                        action.getAttributeNS(ANDROID_NS, "name"));
            }
            if (!handlesView) continue;

            viewFilterCount++;
            Element activity = (Element) filter.getParentNode();
            assertEquals("invite links are handled by the exported launcher only",
                    "activity", activity.getTagName());
            assertEquals(".MainActivity", activity.getAttributeNS(ANDROID_NS, "name"));
            assertEquals("true", activity.getAttributeNS(ANDROID_NS, "exported"));
            assertEquals("only the exact VIEW action is accepted", 1, filterActions.getLength());

            NodeList filterCategories = filter.getElementsByTagName("category");
            assertEquals("only DEFAULT and BROWSABLE categories are accepted",
                    2, filterCategories.getLength());
            boolean hasDefault = false;
            boolean hasBrowsable = false;
            for (int j = 0; j < filterCategories.getLength(); j++) {
                Element category = (Element) filterCategories.item(j);
                String name = category.getAttributeNS(ANDROID_NS, "name");
                hasDefault |= "android.intent.category.DEFAULT".equals(name);
                hasBrowsable |= "android.intent.category.BROWSABLE".equals(name);
            }
            assertTrue(hasDefault);
            assertTrue(hasBrowsable);

            NodeList dataNodes = filter.getElementsByTagName("data");
            assertEquals("deep link filter has one constrained data entry", 1, dataNodes.getLength());
            Element data = (Element) dataNodes.item(0);
            String scheme = data.getAttributeNS(ANDROID_NS, "scheme");
            String host = data.getAttributeNS(ANDROID_NS, "host");
            String pathPrefix = data.getAttributeNS(ANDROID_NS, "pathPrefix");
            boolean isInviteRoute = "nexachat".equals(scheme)
                    && "join".equals(host) && "/".equals(pathPrefix);
            boolean isCustomQrUserRoute = "nexachat".equals(scheme)
                    && "user".equals(host) && "/".equals(pathPrefix);
            boolean isOwnedHttpsQrUserRoute = "https".equals(scheme)
                    && "nexachat.io.vn".equals(host) && "/user/".equals(pathPrefix);
            assertTrue("unexpected VIEW deep link data entry: "
                            + scheme + "://" + host + pathPrefix,
                    isInviteRoute || isCustomQrUserRoute || isOwnedHttpsQrUserRoute);
            assertFalse("HTTPS App Links autoVerify stays disabled in base manifest",
                    "true".equals(filter.getAttributeNS(ANDROID_NS, "autoVerify")));
        }
        assertEquals("only invite and QR user VIEW filters are declared", 3, viewFilterCount);
        assertEquals("no other URL data entries are declared", 3,
                application.getElementsByTagName("data").getLength());

        NodeList actions = application.getElementsByTagName("action");
        for (int i = 0; i < actions.getLength(); i++) {
            Element action = (Element) actions.item(i);
            String name = action.getAttributeNS(ANDROID_NS, "name");
            assertTrue("only the invite VIEW action is external",
                    !"android.intent.action.VIEW".equals(name)
                            || ".MainActivity".equals(
                                    ((Element) action.getParentNode().getParentNode())
                                            .getAttributeNS(ANDROID_NS, "name")));
        }
        NodeList categories = application.getElementsByTagName("category");
        int browsableCount = 0;
        for (int i = 0; i < categories.getLength(); i++) {
            Element category = (Element) categories.item(i);
            String name = category.getAttributeNS(ANDROID_NS, "name");
            if ("android.intent.category.BROWSABLE".equals(name)) {
                browsableCount++;
            }
            assertTrue("only the invite route is browsable",
                    !"android.intent.category.BROWSABLE".equals(name)
                            || ".MainActivity".equals(
                                    ((Element) category.getParentNode().getParentNode())
                                            .getAttributeNS(ANDROID_NS, "name")));
        }
        assertEquals("only invite and QR user BROWSABLE entry points are declared", 3, browsableCount);
    }

    private static void assertEveryPrivateDomainExcluded(Element ruleSet) {
        for (String domain : APP_DATA_DOMAINS) {
            boolean excluded = false;
            NodeList rules = ruleSet.getElementsByTagName("exclude");
            for (int i = 0; i < rules.getLength(); i++) {
                Element rule = (Element) rules.item(i);
                if (domain.equals(rule.getAttribute("domain"))
                        && ".".equals(rule.getAttribute("path"))) {
                    excluded = true;
                    break;
                }
            }
            assertTrue("backup rules must exclude all files in domain " + domain, excluded);
        }
    }

    private static Element applicationElement() throws Exception {
        Document manifest = parse(requiredFile(
                "AndroidManifest.xml", new File(appSourceRoot(), "AndroidManifest.xml")));
        NodeList applications = manifest.getElementsByTagName("application");
        assertEquals(1, applications.getLength());
        return (Element) applications.item(0);
    }

    private static Document parse(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "");
        factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder().parse(file);
    }

    private static File requiredFile(String label, File file) {
        assertTrue(label + " must exist", file.isFile());
        return file;
    }

    private static File appSourceRoot() {
        File[] candidates = {
                new File("src/main"),
                new File("app/src/main"),
                new File("android/app/src/main"),
                new File("../app/src/main")
        };
        for (File candidate : candidates) {
            if (new File(candidate, "AndroidManifest.xml").isFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not locate android app src/main from "
                + new File(".").getAbsolutePath());
    }
}
