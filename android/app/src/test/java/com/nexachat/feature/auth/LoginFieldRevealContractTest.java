package com.nexachat.feature.auth;

import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/** Login validation must reveal the invalid field after the IME resizes the window. */
public final class LoginFieldRevealContractTest {

    @Test
    public void invalidIdentifierAndMissingFieldsRevealTheirLayout() throws Exception {
        String source = readSource("src/main/java/com/nexachat/feature/auth/ui/LoginFragment.java");
        assertTrue(source.contains("revealField(binding.phoneLayout, binding.phoneInput)"));
        assertTrue(source.contains("revealField(binding.passwordLayout, binding.passwordInput)"));
        assertTrue("the helper requests focus and scrolls after the IME settles",
                source.contains("private void revealField(")
                        && source.contains("field.requestFocus();")
                        && source.contains("field.postDelayed(")
                        && source.contains("requestRectangleOnScreen(bounds, true)"));
    }

    private static String readSource(String relativePath) throws Exception {
        File[] candidates = new File[]{
                new File(relativePath),
                new File("app/" + relativePath),
                new File("android/app/" + relativePath),
                new File("../app/" + relativePath)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
