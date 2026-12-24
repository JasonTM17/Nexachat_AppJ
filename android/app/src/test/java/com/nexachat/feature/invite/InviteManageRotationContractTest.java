package com.nexachat.feature.invite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Rotation keeps the invite link option choices (expiry, max uses, approval)
 * so the Create/Rotate action never silently snaps back to defaults.
 */
public final class InviteManageRotationContractTest {

    @Test
    public void inviteOptionsAreSavedAndRestoredBeforeLabelsRender() throws Exception {
        String source = read("com/nexachat/feature/invite/ui/InviteManageFragment.java");
        assertTrue(source.contains("STATE_EXPIRY_DAYS"));
        assertTrue(source.contains("STATE_MAX_USES"));
        assertTrue(source.contains("STATE_APPROVAL_DRAFT"));

        String onCreate = methodBody(source, "public void onCreate(");
        assertTrue("expiry days restored from saved state",
                onCreate.contains("savedInstanceState.getInt(STATE_EXPIRY_DAYS, DEFAULT_EXPIRY_DAYS)"));
        assertTrue("max uses restored from saved state",
                onCreate.contains("savedInstanceState.getInt(STATE_MAX_USES, 0)"));
        assertTrue("approval draft restored from saved state",
                onCreate.contains("savedInstanceState.getBoolean(STATE_APPROVAL_DRAFT, false)"));

        String onSave = methodBody(source, "public void onSaveInstanceState(");
        assertTrue(onSave.contains("outState.putInt(STATE_EXPIRY_DAYS, expiryDays)"));
        assertTrue(onSave.contains("outState.putInt(STATE_MAX_USES, maxUses)"));
        assertTrue(onSave.contains("outState.putBoolean(STATE_APPROVAL_DRAFT, approvalDraft)"));

        String onViewCreated = methodBody(source, "public void onViewCreated(");
        int labels = onViewCreated.indexOf("updateOptionLabels();");
        int create = onViewCreated.indexOf("createOrRotate()");
        assertTrue("option labels must render on view creation", labels >= 0);
        assertTrue("create/rotate uses the restored option fields", create > labels);
        assertFalse("create/rotate must not use hardcoded defaults",
                source.contains("createOrRotate(expiresAt, max, false)"));
        assertTrue("expiry days default stays 7 days",
                source.contains("DEFAULT_EXPIRY_DAYS = 7"));
    }

    @Test
    public void optionAndRevokeDialogsAreDismissedWithTheViewLifecycle() throws Exception {
        String source = read("com/nexachat/feature/invite/ui/InviteManageFragment.java");
        assertTrue(source.contains("expiryDialog"));
        assertTrue(source.contains("maxUsesDialog"));
        assertTrue(source.contains("revokeDialog"));
        String onDestroyView = methodBody(source, "public void onDestroyView(");
        assertTrue(onDestroyView.contains("dismissTrackedDialogs()"));
        int dismissIdx = source.indexOf("private void dismissTrackedDialogs()");
        assertTrue(dismissIdx > 0);
        String cleanup = source.substring(dismissIdx);
        assertTrue(cleanup.contains("expiry.dismiss()"));
        assertTrue(cleanup.contains("uses.dismiss()"));
        assertTrue(cleanup.contains("revoke.dismiss()"));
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
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)}) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
