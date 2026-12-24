package com.nexachat.feature.ui;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.Test;
/**
 * Every bottom sheet extending {@link NexaBottomSheetFragment} must lift its
 * content above the navigation bar / keyboard. The shared scaffold does not
 * apply root insets itself, so each subclass must use the shared sheet hook,
 * the system-bar-only form-sheet hook (window resize handles the IME), or an
 * explicit WindowInsets listener.
 */
public final class SheetInsetsContractTest {

    @Test
    public void everySheetSubclassAppliesBottomWindowInsets() throws Exception {
        Path root = mainJavaRoot();
        List<String> offenders = new ArrayList<>();
        int sheets = 0;
        List<Path> sources;
        try (Stream<Path> files = Files.walk(root)) {
            sources = files.filter(path -> path.toString().endsWith(".java")).toList();
        }
        for (Path file : sources) {
            String source = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (!source.contains("extends NexaBottomSheetFragment")) {
                continue;
            }
            sheets++;
            boolean sharedHook = source.contains("applySheetInsets(");
            boolean formSheetHook = source.contains("ImeInsets.applySystemBarBottomPadding(");
            boolean explicitInsets = source.contains("setOnApplyWindowInsetsListener(")
                    && source.contains("WindowInsetsCompat.Type.systemBars()");
            if (!sharedHook && !formSheetHook && !explicitInsets) {
                offenders.add(root.relativize(file).toString().replace('\\', '/'));
            }
        }
        assertTrue("expected to discover the scaffold sheet subclasses", sheets >= 15);
        assertTrue("every NexaBottomSheetFragment subclass must apply bottom insets: " + offenders,
                offenders.isEmpty());
    }

    @Test
    public void attachmentActionAndMediaSheetsCallTheSharedSheetInsetHook() throws Exception {
        for (String relative : new String[]{
                "com/nexachat/feature/chat/ui/AttachmentPickerSheet.java",
                "com/nexachat/feature/chat/ui/MessageActionSheetFragment.java",
                "com/nexachat/feature/media/ui/MediaPickerSheetFragment.java"}) {
            String source = read(relative);
            int created = source.indexOf("void onViewCreated(");
            assertTrue(relative + " must implement onViewCreated", created >= 0);
            int bodyEnd = source.indexOf("void onDestroyView(", created);
            String body = bodyEnd > created ? source.substring(created, bodyEnd) : source.substring(created);
            assertTrue(relative + " must call applySheetInsets(view) from onViewCreated",
                    body.contains("applySheetInsets(view)"));
        }
    }

    private static Path mainJavaRoot() {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat"),
                Path.of("app/src/main/java/com/nexachat"),
                Path.of("android/app/src/main/java/com/nexachat")}) {
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new AssertionError("Missing main java source root");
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
