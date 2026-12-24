package com.nexachat.feature;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Contract guards for Phase 4 Android Core/Auth/Nav/Lifecycle defects
 * (AN-4, AN-6, AN-7, AN-9, AN-10, AN-12, AN-13, AN-14, AN-16).
 */
public final class Pass4AndroidRegressionContractTest {

    @Test
    public void splashFragmentDefersAndGuardsNavigationAgainstSavedState() throws Exception {
        String src = read("com/nexachat/feature/splash/SplashFragment.java");
        assertTrue("SplashFragment must check isStateSaved()", src.contains("isStateSaved()"));
        assertTrue("SplashFragment must cancel runnable in onStop()", src.contains("public void onStop()"));
        assertTrue("SplashFragment must drain deferred nav in onResume()", src.contains("public void onResume()"));
    }

    @Test
    public void registerFragmentPersistsConfirmPasswordWithoutFlashingMismatch() throws Exception {
        String src = read("com/nexachat/feature/auth/ui/RegisterFragment.java");
        assertTrue("RegisterFragment must persist confirmation across config changes",
                src.contains("STATE_CONFIRMATION") && src.contains("putString(STATE_CONFIRMATION"));
        assertTrue("RegisterFragment must restore confirmPassword safely",
                src.contains("setSaveEnabled(false)"));
    }

    @Test
    public void googleSignInAndLinkDecoupleNonceFetchAndCancelSignalOnTeardown() throws Exception {
        String cred = read("com/nexachat/core/auth/CredentialManagerGoogleSignIn.java");
        assertTrue("CredentialManagerGoogleSignIn must wire CancellationSignal to emitter",
                cred.contains("emitter.setCancellable(cancellationSignal::cancel)"));

        for (String rel : new String[]{
                "com/nexachat/feature/auth/ui/LoginFragment.java",
                "com/nexachat/feature/auth/ui/RegisterFragment.java"}) {
            String src = read(rel);
            assertTrue(rel + " must trigger requestGoogleSignIn without Activity",
                    src.contains("viewModel.requestGoogleSignIn()"));
            assertTrue(rel + " must cancel CancellationSignal in onStop/onDestroyView",
                    src.contains("cancelGoogleSignInSignal()"));
        }

        String profile = read("com/nexachat/feature/profile/ui/ProfileFragment.java");
        assertTrue("ProfileFragment must decouple nonce via requestLink",
                profile.contains("linkedAccountsViewModel.requestLink("));
        assertTrue("ProfileFragment must require passwordless unlink confirmation dialog",
                profile.contains("showPasswordlessGoogleUnlinkConfirmDialog()")
                        && profile.contains("google_unlink_passwordless_confirm"));
    }

    @Test
    public void sixNavigationFragmentsUseSafeNavigation() throws Exception {
        for (String rel : new String[]{
                "com/nexachat/feature/profile/ui/RecoveryEmailManageFragment.java",
                "com/nexachat/feature/inbox/ui/InboxFragment.java",
                "com/nexachat/feature/contacts/ui/ContactsFragment.java",
                "com/nexachat/feature/contacts/ui/UserSearchFragment.java",
                "com/nexachat/feature/auth/ui/LoginFragment.java",
                "com/nexachat/feature/auth/ui/RegisterFragment.java"}) {
            String src = read(rel);
            assertTrue(rel + " must use SafeNavigation.navigateIfAt",
                    src.contains("SafeNavigation.navigateIfAt"));
            assertFalse(rel + " must not call raw findNavController().navigate(",
                    src.contains("findNavController(this).navigate("));
        }
    }

    @Test
    public void userSearchStatesAreMutuallyExclusiveAndAddMemberSheetSafeDismisses() throws Exception {
        String search = read("com/nexachat/feature/contacts/ui/UserSearchFragment.java");
        assertTrue("UserSearchFragment error must yield to loading",
                search.contains("boolean showError = !showLoading && error != null;"));
        assertTrue("UserSearchFragment list must yield to loading and error",
                search.contains("boolean showList = !showLoading && !showError && !users.isEmpty();"));

        String sheet = read("com/nexachat/feature/group/ui/AddMemberSheetFragment.java");
        assertTrue("AddMemberSheetFragment must use dismissAllowingStateLoss guard",
                sheet.contains("dismissAllowingStateLoss()"));
        assertTrue("AddMemberSheetFragment must clear adapter in onDestroyView",
                sheet.contains("setAdapter(null)"));
    }

    @Test
    public void loginPreservesInvalidIdentifierAcrossPasswordTypingAndLocaleUsesSystemConfig() throws Exception {
        String login = read("com/nexachat/feature/auth/ui/LoginFragment.java");
        assertTrue("LoginFragment must track invalidIdentifierDisplayed",
                login.contains("invalidIdentifierDisplayed"));

        String locale = read("com/nexachat/core/common/AppLocaleManager.java");
        assertTrue("AppLocaleManager must resolve SYSTEM locale from Resources.getSystem()",
                locale.contains("Resources.getSystem()"));
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
