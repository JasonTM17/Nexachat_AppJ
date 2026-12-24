package com.nexachat.feature.summary;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Summary share/copy headings, header dates and citation timestamps follow the
 * app's resource locale, not the JVM default (which can stay on the device
 * language after a cold start with a per-app locale on API 33+).
 */
public final class SummaryLocaleContractTest {

    @Test
    public void summaryShareHeaderAndCitationsUseTheContextLocale() throws Exception {
        String sheet = read("com/nexachat/feature/summary/ui/SummaryBottomSheetFragment.java");
        String share = methodBody(sheet, "private String shareText(");
        assertTrue("share text must resolve the context resource locale",
                share.contains("AppLocaleManager.contextLocale(requireContext())"));
        assertFalse("Locale.getDefault mixes device language into app-language share text",
                share.contains("Locale.getDefault()"));

        String header = methodBody(sheet, "private String resultHeader(");
        assertTrue("result header date must use the context resource locale",
                header.contains("AppLocaleManager.contextLocale(requireContext())"));
        assertFalse("result header must not format its date with the JVM default locale",
                header.contains("Locale.getDefault()"));

        String binder = read("com/nexachat/feature/summary/ui/SummarySheetContentBinder.java");
        int citations = binder.indexOf("private void bindCitations(");
        assertTrue("bindCitations must exist", citations >= 0);
        String citationBody = binder.substring(citations);
        assertTrue("citation timestamps must use the context resource locale",
                citationBody.contains("AppLocaleManager.contextLocale(context)"));
        assertFalse("citation timestamps must not use the JVM default locale",
                citationBody.contains("Locale.getDefault()"));

        String localeManager = read("com/nexachat/core/common/AppLocaleManager.java");
        String helper = methodBody(localeManager, "public static Locale contextLocale(");
        assertTrue("contextLocale must read the context resource configuration",
                helper.contains("getResources()") && helper.contains("getConfiguration()")
                        && helper.contains("getLocales()"));
        assertTrue("contextLocale must fall back to Locale.getDefault when no locale is configured",
                helper.contains("Locale.getDefault()"));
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

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[] {
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)}) {
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
