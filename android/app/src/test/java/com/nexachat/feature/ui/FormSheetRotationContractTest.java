package com.nexachat.feature.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Rotation after a form error must not wipe the retained ViewModel error:
 * transient state is only cleared on a fresh open (savedInstanceState == null)
 * and the scaffold onDismiss teardown must skip clearing while the host is
 * changing configurations.
 */
public final class FormSheetRotationContractTest {

    @Test
    public void pollCreateSheetClearsOnlyOnFreshOpenAndKeepsLocalValidationError() throws Exception {
        String source = read("com/nexachat/feature/poll/ui/PollCreateSheet.java");
        String onViewCreated = methodBody(source, "public void onViewCreated(");
        int fresh = onViewCreated.indexOf("if (savedInstanceState == null) {");
        int clear = onViewCreated.indexOf("viewModel.clearCreateState();");
        assertTrue("fresh-open branch must exist", fresh >= 0);
        assertTrue("create state may only be cleared inside the fresh-open branch",
                clear > fresh);
        assertTrue("no clearCreateState may run before the fresh-open guard",
                onViewCreated.indexOf("clearCreateState()") > fresh
                        && onViewCreated.indexOf("clearCreateState()")
                        == onViewCreated.lastIndexOf("clearCreateState()"));

        String onDismiss = methodBody(source, "public void onDismiss(");
        assertTrue("rotation teardown must not clear the create state",
                onDismiss.contains("isChangingConfigurations()"));

        assertTrue("local validation error must have a saved-state key",
                source.contains("STATE_LOCAL_ERROR"));
        String save = methodBody(source, "public void onSaveInstanceState(");
        assertTrue(save.contains("outState.putString(STATE_LOCAL_ERROR"));
        String restore = methodBody(source, "private void restoreForm(");
        assertTrue(restore.contains("state.getString(STATE_LOCAL_ERROR)"));
        String render = methodBody(source, "private void render(@NonNull PollUiState");
        assertTrue("render must keep showing a restored local validation error",
                render.contains("localValidationError"));
    }

    @Test
    public void reminderEditorSheetClearsOnlyOnFreshOpenAndSkipsRotationDismiss() throws Exception {
        String source = read("com/nexachat/feature/reminder/ui/ReminderEditorSheet.java");
        String onViewCreated = methodBody(source, "public void onViewCreated(");
        int fresh = onViewCreated.indexOf("if (savedInstanceState == null) {");
        int clear = onViewCreated.indexOf("viewModel.clearEditorState();");
        int open = onViewCreated.indexOf("viewModel.openEditor();");
        assertTrue("fresh-open branch must exist", fresh >= 0);
        assertTrue("clearEditorState may only run inside the fresh-open branch",
                clear > fresh && onViewCreated.indexOf("clearEditorState()") > fresh
                        && onViewCreated.indexOf("clearEditorState()")
                        == onViewCreated.lastIndexOf("clearEditorState()"));
        assertTrue("openEditor may only run inside the fresh-open branch",
                open > fresh && onViewCreated.indexOf("openEditor()") > fresh
                        && onViewCreated.indexOf("openEditor()")
                        == onViewCreated.lastIndexOf("openEditor()"));

        String onDismiss = methodBody(source, "public void onDismiss(");
        assertTrue("rotation teardown must not clear the editor error",
                onDismiss.contains("isChangingConfigurations()"));
    }

    @Test
    public void scheduleSendSheetOpensSchedulerOnlyOnFreshOpen() throws Exception {
        String source = read("com/nexachat/feature/scheduled/ui/ScheduleSendSheet.java");
        String onViewCreated = methodBody(source, "public void onViewCreated(");
        int fresh = onViewCreated.indexOf("if (savedInstanceState == null) {");
        int open = onViewCreated.indexOf("viewModel.openScheduler();");
        assertTrue("fresh-open branch must exist", fresh >= 0);
        assertTrue("openScheduler may only run inside the fresh-open branch",
                open > fresh && onViewCreated.indexOf("openScheduler()") > fresh
                        && onViewCreated.indexOf("openScheduler()")
                        == onViewCreated.lastIndexOf("openScheduler()"));
    }

    @Test
    public void reportSheetReleasesInFlightLockWhenRecreatedAndResyncsSubmit() throws Exception {
        String source = read("com/nexachat/feature/safety/ui/ReportSheetFragment.java");
        String onDestroyView = methodBody(source, "public void onDestroyView(");
        assertTrue("rotation cancels the report subscription, so the in-flight lock must reset",
                onDestroyView.contains("submitting = false"));
        assertTrue(onDestroyView.contains("disposables.clear()"));
        String restored = methodBody(source, "public void onViewStateRestored(");
        assertTrue("restored chip selection arrives after onViewCreated; resync submit there",
                restored.contains("refreshSubmitEnabled()"));
        String viewCreated = methodBody(source, "public void onViewCreated(");
        assertTrue(viewCreated.contains("refreshSubmitEnabled()"));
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
