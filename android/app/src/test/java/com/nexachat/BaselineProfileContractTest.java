package com.nexachat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.Test;
/**
 * Guards the hand-authored ART profiles under {@code src/main/baselineProfiles}.
 *
 * <p>AGP 9.5.3 compiles {@code baseline-prof.txt} (plus AAR library profiles) into the packaged
 * {@code assets/dexopt/baseline.prof} and passes {@code startup-prof.txt} to R8 for startup dex
 * layout; it does not merge {@code startup-prof.txt} into {@code baseline.prof}. Startup rules must
 * therefore also appear in {@code baseline-prof.txt}.
 */
public final class BaselineProfileContractTest {

    private static final Pattern CLASS_RULE = Pattern.compile("^L[A-Za-z0-9_/$]+;$");
    private static final Pattern METHOD_RULE = Pattern.compile(
            "^(?:[HSP]+)L[A-Za-z0-9_/$]+;->(?:<init>|<clinit>|[A-Za-z_$][A-Za-z0-9_$]*)"
                    + "\\([^)]*\\)(?:V|Z|B|C|S|I|J|F|D|\\[*(?:L[A-Za-z0-9_/$]+;))$");

    @Test
    public void profilesAreWellFormedFlaggedAndNonTrivial() throws Exception {
        List<String> baseline = rules("baseline-prof.txt");
        List<String> startup = rules("startup-prof.txt");
        assertTrue("baseline profile must be non-trivial", baseline.size() >= 250);
        assertTrue("startup profile must be non-trivial", startup.size() >= 150);
        for (String rule : baseline) {
            assertValid(rule, "baseline-prof.txt");
        }
        for (String rule : startup) {
            assertValid(rule, "startup-prof.txt");
        }
        assertNoDuplicates(baseline, "baseline-prof.txt");
        assertNoDuplicates(startup, "startup-prof.txt");
        boolean flaggedMethod = baseline.stream().anyMatch(r -> !CLASS_RULE.matcher(r).matches());
        assertTrue("baseline must contain method rules with HSP flags", flaggedMethod);
    }

    @Test
    public void startupRulesAreSubsetOfBaselineRules() throws Exception {
        Set<String> baseline = new LinkedHashSet<>(rules("baseline-prof.txt"));
        List<String> missing = new ArrayList<>();
        for (String rule : rules("startup-prof.txt")) {
            if (!baseline.contains(rule)) {
                missing.add(rule);
            }
        }
        assertTrue(
                "startup-prof.txt rules missing from baseline-prof.txt (AGP does not merge them "
                        + "into baseline.prof): " + missing,
                missing.isEmpty());
    }

    @Test
    public void profilesCoverColdStartAndFirstScreens() throws Exception {
        String baseline = String.join("\n", rules("baseline-prof.txt"));
        String startup = String.join("\n", rules("startup-prof.txt"));
        String[] requiredStartup = {
                "Lcom/nexachat/NexaChatApp;",
                "Lcom/nexachat/Hilt_NexaChatApp;",
                "Lcom/nexachat/DaggerNexaChatApp_HiltComponents_SingletonC$ComponentImpl;",
                "Lcom/nexachat/MainActivity;",
                "Lcom/nexachat/core/ui/activity/NexaHostActivity;->onCreate(Landroid/os/Bundle;)V",
                "Lcom/nexachat/data/repository/SettingsRepository;->currentThemeMode()Lcom/nexachat/data/model/ThemeMode;",
                "Lcom/nexachat/feature/auth/viewmodel/SplashViewModel;",
                "Lcom/nexachat/feature/auth/ui/LoginFragment;",
                "Lcom/nexachat/feature/inbox/ui/InboxFragment;->onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
                "Lcom/nexachat/feature/inbox/viewmodel/InboxViewModel;->",
                "androidx/profileinstaller/ProfileInstallerInitializer;",
        };
        for (String rule : requiredStartup) {
            assertTrue("startup profile missing " + rule, startup.contains(rule));
            assertTrue("baseline profile missing startup rule " + rule, baseline.contains(rule));
        }
        String[] requiredBaseline = {
                "Lcom/nexachat/feature/inbox/adapter/ConversationListAdapter;",
                "Lcom/nexachat/core/database/dao/ConversationDao_Impl;",
                "Lcom/nexachat/feature/feed/ui/PublicFeedFragment;->render(",
                "Lcom/nexachat/feature/feed/adapter/PostAdapter;",
                "Lcom/nexachat/feature/feed/viewmodel/FeedViewModel;",
        };
        for (String rule : requiredBaseline) {
            assertTrue("baseline profile missing " + rule, baseline.contains(rule));
        }
    }

    @Test
    public void mergedDebugManifestKeepsProfileInstaller() throws Exception {
        Path manifestsRoot = Path.of("build/intermediates/merged_manifests");
        if (!Files.isDirectory(manifestsRoot)) {
            manifestsRoot = Path.of("android/app/build/intermediates/merged_manifests");
        }
        assertTrue("missing merged manifests at " + manifestsRoot, Files.isDirectory(manifestsRoot));
        List<Path> debugManifests = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.walk(manifestsRoot, 4)) {
            paths.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals("AndroidManifest.xml"))
                    .filter(p -> p.toString().replace('\\', '/').matches(".*/merged_manifests/[^/]*[Dd]ebug[^/]*/.*"))
                    .forEach(debugManifests::add);
        }
        assertFalse("no merged debug manifest was produced for unit tests", debugManifests.isEmpty());
        for (Path manifest : debugManifests) {
            String text = new String(Files.readAllBytes(manifest), StandardCharsets.UTF_8);
            assertTrue(manifest + " must keep AndroidX Startup InitializationProvider",
                    text.contains("androidx.startup.InitializationProvider"));
            assertTrue(manifest + " must keep ProfileInstallerInitializer",
                    text.contains("androidx.profileinstaller.ProfileInstallerInitializer"));
            assertTrue(manifest + " must keep ProfileInstallReceiver",
                    text.contains("androidx.profileinstaller.ProfileInstallReceiver"));
        }
    }

    private static void assertValid(String rule, String file) {
        assertFalse(file + " rule contains whitespace: " + rule, rule.chars().anyMatch(Character::isWhitespace));
        boolean ok = CLASS_RULE.matcher(rule).matches() || METHOD_RULE.matcher(rule).matches();
        assertTrue(file + " has invalid rule: " + rule, ok);
    }

    private static void assertNoDuplicates(List<String> rules, String file) {
        Set<String> unique = new LinkedHashSet<>(rules);
        assertTrue(file + " contains duplicate rules", unique.size() == rules.size());
    }

    private static List<String> rules(String name) throws Exception {
        String text = read(Path.of("src/main/baselineProfiles").resolve(name));
        List<String> rules = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (!line.isEmpty() && !line.startsWith("#")) {
                rules.add(line);
            }
        }
        return rules;
    }

    private static String read(Path relative) throws Exception {
        Path source = relative;
        if (!Files.exists(source)) {
            source = Path.of("android").resolve("app").resolve(relative);
        }
        if (!Files.exists(source)) {
            source = Path.of("android").resolve(relative);
        }
        assertTrue("missing source " + relative, Files.exists(source));
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}
