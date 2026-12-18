package com.nexachat.security;

import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/** SDK 37 is required to compile Glide and OkHttp. Target and device floor remain unchanged. */
public final class PlayTargetSdkContractTest {

    @Test
    public void releaseTargetsAndroid16WithCompatibleAgp() throws Exception {
        String gradle = read(locate(
                new File("build.gradle"),
                new File("app/build.gradle"),
                new File("android/app/build.gradle")));
        String catalog = read(locate(
                new File("../gradle/libs.versions.toml"),
                new File("gradle/libs.versions.toml"),
                new File("android/gradle/libs.versions.toml")));

        assertTrue("Play installs must contain all offline locales",
                Pattern.compile("bundle\\s*\\{\\s*language\\s*\\{\\s*enableSplit\\s*=\\s*false\\s*}")
                        .matcher(gradle).find());
        assertEqualsToken("compileSdk", 37, gradle);
        assertEqualsToken("minSdk", 26, gradle);
        assertEqualsToken("targetSdk", 36, gradle);
        Matcher agp = Pattern.compile("(?m)^agp\\s*=\\s*\"(\\d+)\\.(\\d+)\\.(\\d+)\"")
                .matcher(catalog);
        assertTrue("version catalog must pin AGP", agp.find());
        int major = Integer.parseInt(agp.group(1));
        int minor = Integer.parseInt(agp.group(2));
        assertTrue("Use AGP 9.5+ on the 9.x line for API 37 and Kotlin 2.4 metadata",
                major == 9 && minor >= 5);
    }

    @Test
    public void media3GuavaIsPinnedPastDeserializationCve() throws Exception {
        String catalog = read(locate(
                new File("../gradle/libs.versions.toml"),
                new File("gradle/libs.versions.toml"),
                new File("android/gradle/libs.versions.toml")));
        String gradle = read(locate(
                new File("build.gradle"),
                new File("app/build.gradle"),
                new File("android/app/build.gradle")));
        assertTrue("catalog must pin Guava 33.8.0-android (CVE-2026-102554)",
                catalog.contains("guava = \"33.8.0-android\""));
        assertTrue("app must constrain the Media3 Guava transitive to that pin",
                gradle.contains("constraints {") && gradle.contains("libs.guava"));
    }

    private static void assertEqualsToken(String name, int expected, String gradle) {
        Matcher matcher = Pattern.compile("(?m)^\\s*" + name + "\\s*=\\s*(\\d+)").matcher(gradle);
        assertTrue(name + " must be declared", matcher.find());
        assertTrue(name + " must be " + expected + " but was " + matcher.group(1),
                Integer.parseInt(matcher.group(1)) == expected);
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static File locate(File... candidates) {
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not locate Android Gradle files from "
                + new File(".").getAbsolutePath());
    }
}
