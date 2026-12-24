package com.nexachat.architecture;

import static org.junit.Assert.assertTrue;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;
/**
 * Shrink-only layering ratchet for the Android UI boundary (architecture audit H1/H2/M3).
 *
 * <p>Rules:
 * <ol>
 *   <li>Fragment/Activity/Dialog/Sheet classes must not {@code @Inject} data or network
 *       collaborators (repositories, DAOs, Retrofit APIs, stores, OkHttp, TokenStore, core
 *       network/realtime singletons). Screens observe ViewModel state and forward events;
 *       data access belongs in the ViewModel/repository.</li>
 *   <li>ViewModels must not import or reference {@code com.nexachat.core.network.dto.*} wire
 *       beans. Repositories map wire DTOs to feature/domain models first.</li>
 * </ol>
 *
 * <p>Both allowlists are exact snapshots of legacy violations at the time the guard was added.
 * They may only shrink: new violations fail, and stale allowlist entries fail so they must be
 * removed. Never add a new entry to make a change pass.
 */
public final class ArchitectureLayeringGuardTest {

    /** Exact legacy UI data/network injections: {@code class#field:resolvedType}. Shrink-only. */
    private static final Set<String> LEGACY_UI_DATA_INJECTIONS = Set.of(
            "com.nexachat.call.ui.CallActivity#firebaseEphemeralStateSource:com.nexachat.core.realtime.ephemeral.FirebaseEphemeralStateSource",
            "com.nexachat.core.ui.activity.NexaHostActivity#conversations:com.nexachat.core.database.dao.ConversationDao",
            "com.nexachat.core.ui.activity.NexaHostActivity#realtimeSession:com.nexachat.core.network.stomp.RealtimeSession",
            "com.nexachat.core.ui.activity.NexaHostActivity#tokenRefresher:com.nexachat.core.network.client.TokenRefresher",
            "com.nexachat.feature.archive.ui.ArchiveFragment#attachmentRepository:com.nexachat.data.repository.AttachmentRepository",
            "com.nexachat.feature.ask.ui.AskBottomSheetFragment#consentRepository:com.nexachat.summary.repository.AiConsentRepository",
            "com.nexachat.feature.chat.ui.ChatFragment#contactsRepository:com.nexachat.data.repository.ContactsRepository",
            "com.nexachat.feature.chat.ui.ChatFragment#conversationRepository:com.nexachat.data.repository.ConversationRepository",
            "com.nexachat.feature.chat.ui.ChatFragment#groupInfoRepository:com.nexachat.feature.group.repository.GroupInfoRepository",
            "com.nexachat.feature.chat.ui.ChatFragment#linkPreviewRepository:com.nexachat.feature.chat.link.LinkPreviewRepository",
            "com.nexachat.feature.chat.ui.ChatFragment#settingsRepository:com.nexachat.data.repository.SettingsRepository",
            "com.nexachat.feature.chat.map.ui.LocationPickerDialog#mapsRepository:com.nexachat.feature.chat.map.repository.MapsRepository",
            "com.nexachat.feature.contacts.ui.QrFriendSheetFragment#contactsRepository:com.nexachat.data.repository.ContactsRepository",
            "com.nexachat.feature.contacts.ui.UserSearchFragment#tokenStore:com.nexachat.core.storage.TokenStore",
            "com.nexachat.feature.feed.ui.AuthorProfileSheetFragment#contactsRepository:com.nexachat.data.repository.ContactsRepository",
            "com.nexachat.feature.feed.ui.AuthorProfileSheetFragment#feedRepository:com.nexachat.feature.feed.repository.FeedRepository",
            "com.nexachat.feature.feed.ui.FeedNoticeDialogFragment#noticeStore:com.nexachat.feature.feed.repository.FeedNoticeStore",
            "com.nexachat.feature.feed.ui.PostDetailFragment#contactsRepository:com.nexachat.data.repository.ContactsRepository",
            "com.nexachat.feature.feed.ui.PostDetailFragment#conversationRepository:com.nexachat.data.repository.ConversationRepository",
            "com.nexachat.feature.feed.ui.PostDetailFragment#okHttpClient:okhttp3.OkHttpClient",
            "com.nexachat.feature.feed.ui.PublicFeedFragment#activityApi:com.nexachat.feature.activity.api.ActivityApi",
            "com.nexachat.feature.feed.ui.PublicFeedFragment#contactsRepository:com.nexachat.data.repository.ContactsRepository",
            "com.nexachat.feature.feed.ui.PublicFeedFragment#conversationRepository:com.nexachat.data.repository.ConversationRepository",
            "com.nexachat.feature.feed.ui.PublicFeedFragment#notesRepository:com.nexachat.feature.notes.repository.NotesRepository",
            "com.nexachat.feature.feed.ui.PublicFeedFragment#noticeStore:com.nexachat.feature.feed.repository.FeedNoticeStore",
            "com.nexachat.feature.feed.ui.PublicFeedFragment#okHttpClient:okhttp3.OkHttpClient",
            "com.nexachat.feature.feed.adapter.ReactionPeopleSheet#repository:com.nexachat.feature.feed.repository.FeedRepository",
            "com.nexachat.feature.feed.ui.ShortVideoFragment#client:okhttp3.OkHttpClient",
            "com.nexachat.feature.feed.ui.ShortVideoFragment#conversationRepository:com.nexachat.data.repository.ConversationRepository",
            "com.nexachat.feature.feed.ui.ShortVideoFragment#repository:com.nexachat.feature.feed.repository.FeedRepository",
            "com.nexachat.feature.feed.ui.ShortVideoFragment#tokenStore:com.nexachat.core.storage.TokenStore",
            "com.nexachat.feature.groupcall.ui.GroupCallActivity#events:com.nexachat.core.network.client.SessionEvents",
            "com.nexachat.feature.groupcall.ui.GroupCallActivity#http:okhttp3.OkHttpClient",
            "com.nexachat.feature.groupcall.ui.GroupCallActivity#tokens:com.nexachat.core.storage.TokenStore",
            "com.nexachat.feature.inbox.ui.InboxFragment#notesRepository:com.nexachat.feature.notes.repository.NotesRepository",
            "com.nexachat.feature.inbox.ui.InboxFragment#operations:com.nexachat.data.support.SessionOperationTracker",
            "com.nexachat.feature.inbox.ui.InboxFragment#safety:com.nexachat.feature.safety.repository.SafetyRepository",
            "com.nexachat.feature.inbox.ui.InboxFragment#settingsRepository:com.nexachat.data.repository.SettingsRepository",
            "com.nexachat.feature.media.ui.MediaViewerFragment#attachmentRepository:com.nexachat.data.repository.AttachmentRepository",
            "com.nexachat.feature.profile.ui.ProfileFragment#consentRepository:com.nexachat.summary.repository.AiConsentRepository",
            "com.nexachat.feature.safety.ui.ReportSheetFragment#notesRepository:com.nexachat.feature.notes.repository.NotesRepository",
            "com.nexachat.feature.safety.ui.ReportSheetFragment#safetyRepository:com.nexachat.feature.safety.repository.SafetyRepository",
            "com.nexachat.feature.summary.ui.SummaryBottomSheetFragment#consentRepository:com.nexachat.summary.repository.AiConsentRepository"
    );

    /** Exact legacy ViewModels touching core/network/dto wire types. Shrink-only. */
    private static final Set<String> LEGACY_VIEWMODEL_NETWORK_DTO_IMPORTS = Set.of(
            "com.nexachat.feature.auth.viewmodel.AuthViewModel",
            "com.nexachat.feature.auth.viewmodel.CompleteProfileViewModel",
            "com.nexachat.feature.chat.viewmodel.ChatViewModel",
            "com.nexachat.feature.chat.voice.viewmodel.VoicePlaybackViewModel",
            "com.nexachat.feature.contacts.viewmodel.ContactsViewModel",
            "com.nexachat.feature.encryption.viewmodel.EncryptionViewModel",
            "com.nexachat.feature.feed.viewmodel.PersonalWallpaperViewModel",
            "com.nexachat.feature.media.viewmodel.MediaViewerViewModel",
            "com.nexachat.feature.profile.viewmodel.DeleteAccountViewModel",
            "com.nexachat.feature.profile.viewmodel.LinkedAccountsViewModel",
            "com.nexachat.feature.profile.viewmodel.ProfileViewModel",
            "com.nexachat.feature.profile.viewmodel.RecoveryEmailFormViewModel",
            "com.nexachat.feature.profile.viewmodel.RecoveryEmailManageViewModel",
            "com.nexachat.feature.profile.viewmodel.RecoveryEmailOtpViewModel"
    );

    private static final String NETWORK_DTO_PACKAGE = "com.nexachat.core.network.dto.";
    private static final String PATTERN_HINT =
            "Pattern: Fragment/Activity/Dialog/Sheet observe ViewModel state and forward events;"
                    + " repositories/DAOs/APIs/OkHttp/TokenStore stay in ViewModels or repositories."
                    + " Wire DTOs (com.nexachat.core.network.dto.* and feature dto/ packages) are"
                    + " mapped to feature/domain models inside the repository and must not become"
                    + " ViewModel/UI state. See android/app/src/main/java/com/nexachat/data/README.md.";

    private static final Pattern PACKAGE =
            Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    private static final Pattern IMPORT =
            Pattern.compile("(?m)^\\s*import\\s+(static\\s+)?([\\w.]+(?:\\.\\*)?)\\s*;");
    private static final Pattern TYPE_DECL = Pattern.compile(
            "\\b(?:class|record)\\s+([A-Za-z_$][\\w$]*)(?:\\s*<[^>{]*>)?"
                    + "(?:\\s+extends\\s+([\\w.]+)(?:\\s*<[^>{]*>)?)?");
    private static final Pattern INJECT_FIELD = Pattern.compile(
            "@(?:javax\\.inject\\.)?Inject\\b"
                    + "(?:\\s*@[\\w.]+(?:\\s*\\([^)]*\\))?)*"
                    + "(?:\\s+(?:public|protected|private|static|final|volatile|transient))*\\s+"
                    + "([\\w.$]+(?:\\s*<[^;{}()]*>)?(?:\\s*\\[\\s*\\])*)\\s+"
                    + "([A-Za-z_$][\\w$]*)\\s*(?==|;|,)");
    private static final Pattern DATA_LAYER_IMPL =
            Pattern.compile(".*(Repository|Dao|Api|Store)(Impl)?$");

    private static UiScan uiScan;
    private static ViewModelScan viewModelScan;

    @Test
    public void uiClassesDoNotInjectDataOrNetworkLayerFields() throws Exception {
        UiScan scan = uiScan();
        assertTrue(
                "Expected to scan at least 30 UI classes (Fragment/Activity/Dialog/Sheet);"
                        + " source discovery may be broken (found " + scan.uiClassCount + ")",
                scan.uiClassCount >= 30);

        List<String> violations = new ArrayList<>();
        for (String key : scan.dataLayerInjections) {
            if (!LEGACY_UI_DATA_INJECTIONS.contains(key)) {
                violations.add(key);
            }
        }
        assertTrue(
                "UI classes must not @Inject data/network-layer types (repositories, DAOs,"
                        + " Retrofit APIs, stores, OkHttpClient, TokenStore, core network/realtime"
                        + " singletons). Move the work into the screen's ViewModel instead of adding"
                        + " a new field or allowlist entry.\n" + PATTERN_HINT
                        + "\nNew violations:\n  " + String.join("\n  ", violations),
                violations.isEmpty());
    }

    @Test
    public void legacyUiDataInjectionAllowlistIsShrinkOnly() throws Exception {
        UiScan scan = uiScan();
        Set<String> stale = new LinkedHashSet<>(LEGACY_UI_DATA_INJECTIONS);
        stale.removeAll(scan.dataLayerInjections);
        assertTrue(
                "LEGACY_UI_DATA_INJECTIONS contains entries that no longer exist in the"
                        + " source. Remove them from the allowlist (shrink-only ratchet;"
                        + " never rewrite an entry to keep a new bypass).\nStale entries:\n  "
                        + String.join("\n  ", stale),
                stale.isEmpty());
    }

    @Test
    public void viewModelsDoNotUseNetworkWireDtos() throws Exception {
        ViewModelScan scan = viewModelScan();
        assertTrue(
                "Expected to scan at least 20 *ViewModel.java files; source discovery may be"
                        + " broken (found " + scan.scannedCount + ")",
                scan.scannedCount >= 20);

        List<String> violations = new ArrayList<>();
        for (String viewModel : scan.networkDtoConsumers.keySet()) {
            if (!LEGACY_VIEWMODEL_NETWORK_DTO_IMPORTS.contains(viewModel)) {
                violations.add(viewModel + " (" + scan.networkDtoConsumers.get(viewModel) + ")");
            }
        }
        assertTrue(
                "ViewModels must not import or reference com.nexachat.core.network.dto.* wire"
                        + " types. Map wire DTOs to feature/domain models in the repository before"
                        + " exposing them to a ViewModel/UiState.\n" + PATTERN_HINT
                        + "\nNew violations:\n  " + String.join("\n  ", violations),
                violations.isEmpty());
    }

    @Test
    public void legacyViewModelNetworkDtoAllowlistIsShrinkOnly() throws Exception {
        ViewModelScan scan = viewModelScan();
        Set<String> stale = new LinkedHashSet<>(LEGACY_VIEWMODEL_NETWORK_DTO_IMPORTS);
        stale.removeAll(scan.networkDtoConsumers.keySet());
        assertTrue(
                "LEGACY_VIEWMODEL_NETWORK_DTO_IMPORTS contains ViewModels that no longer touch"
                        + " com.nexachat.core.network.dto.*. Remove them from the allowlist"
                        + " (shrink-only ratchet).\nStale entries:\n  "
                        + String.join("\n  ", stale),
                stale.isEmpty());
    }

    private static UiScan uiScan() throws IOException {
        if (uiScan == null) {
            uiScan = scanUiInjections(sourceRoot());
        }
        return uiScan;
    }

    private static ViewModelScan viewModelScan() throws IOException {
        if (viewModelScan == null) {
            viewModelScan = scanViewModels(sourceRoot());
        }
        return viewModelScan;
    }

    private static UiScan scanUiInjections(Path sourceRoot) throws IOException {
        Map<String, ClassInfo> classes = parseClasses(sourceRoot);
        Set<String> dataLayerInjections = new LinkedHashSet<>();
        int uiClassCount = 0;
        for (ClassInfo info : classes.values()) {
            if (!isUiClass(info.fqn, classes, new LinkedHashSet<>())) {
                continue;
            }
            uiClassCount++;
            Matcher matcher = INJECT_FIELD.matcher(info.source);
            while (matcher.find()) {
                String resolvedType = resolveType(matcher.group(1), info, classes);
                if (!isDataOrNetworkType(resolvedType)) {
                    continue;
                }
                dataLayerInjections.add(info.fqn + "#" + matcher.group(2) + ":" + resolvedType);
            }
        }
        return new UiScan(uiClassCount, dataLayerInjections);
    }

    private static ViewModelScan scanViewModels(Path sourceRoot) throws IOException {
        Map<String, String> networkDtoConsumers = new TreeMap<>();
        int scannedCount = 0;
        for (Path file : javaFiles(sourceRoot)) {
            String filename = file.getFileName().toString();
            if (!filename.endsWith("ViewModel.java")) {
                continue;
            }
            scannedCount++;
            String source = stripNoise(read(file));
            if (!source.contains(NETWORK_DTO_PACKAGE)) {
                continue;
            }
            Matcher pkgMatcher = PACKAGE.matcher(source);
            String pkg = pkgMatcher.find() ? pkgMatcher.group(1) : "";
            String stem = filename.substring(0, filename.length() - ".java".length());
            String fqn = pkg.isEmpty() ? stem : pkg + "." + stem;
            networkDtoConsumers.put(fqn, file.getFileName().toString());
        }
        return new ViewModelScan(scannedCount, networkDtoConsumers);
    }

    private static Map<String, ClassInfo> parseClasses(Path sourceRoot) throws IOException {
        Map<String, ClassInfo> classes = new TreeMap<>();
        for (Path file : javaFiles(sourceRoot)) {
            String source = stripNoise(read(file));
            Matcher packageMatcher = PACKAGE.matcher(source);
            String pkg = packageMatcher.find() ? packageMatcher.group(1) : "";
            List<String> imports = new ArrayList<>();
            Matcher importMatcher = IMPORT.matcher(source);
            while (importMatcher.find()) {
                if (importMatcher.group(1) == null) {
                    imports.add(importMatcher.group(2));
                }
            }
            Matcher typeMatcher = TYPE_DECL.matcher(source);
            if (!typeMatcher.find()) {
                continue;
            }
            String name = typeMatcher.group(1);
            String extendsType = typeMatcher.group(2);
            String fqn = pkg.isEmpty() ? name : pkg + "." + name;
            classes.put(fqn, new ClassInfo(fqn, pkg, imports, extendsType, source));
        }
        return classes;
    }

    private static boolean isUiClass(
            String fqn, Map<String, ClassInfo> classes, Set<String> visiting) {
        ClassInfo info = classes.get(fqn);
        if (info == null) {
            return hasUiSuffix(simpleName(fqn));
        }
        if (!visiting.add(fqn) || info.extendsType == null) {
            return false;
        }
        String parent = resolveType(info.extendsType, info, classes);
        if (isUiClass(parent, classes, visiting)) {
            return true;
        }
        return hasUiSuffix(simpleName(parent));
    }

    private static boolean hasUiSuffix(String simpleName) {
        return simpleName.endsWith("Fragment")
                || simpleName.endsWith("Activity")
                || simpleName.endsWith("Dialog")
                || simpleName.endsWith("Sheet");
    }

    private static boolean isDataOrNetworkType(String fqn) {
        if (fqn.startsWith("com.nexachat.data.")
                || fqn.startsWith("com.nexachat.core.network.")
                || fqn.startsWith("com.nexachat.core.database.")
                || fqn.startsWith("com.nexachat.core.storage.")
                || fqn.startsWith("com.nexachat.core.realtime.")
                || fqn.equals("okhttp3.OkHttpClient")
                || fqn.startsWith("okhttp3.OkHttpClient$")) {
            return true;
        }
        return DATA_LAYER_IMPL.matcher(simpleName(fqn)).matches();
    }

    private static String resolveType(
            String rawType, ClassInfo info, Map<String, ClassInfo> classes) {
        String type = rawType.trim();
        int generic = type.indexOf('<');
        if (generic >= 0) {
            type = type.substring(0, generic).trim();
        }
        int array = type.indexOf('[');
        if (array >= 0) {
            type = type.substring(0, array).trim();
        }
        if (type.isEmpty() || type.contains(".")) {
            return type;
        }
        for (String imported : info.imports) {
            if (!imported.endsWith(".*") && imported.endsWith("." + type)) {
                return imported;
            }
        }
        for (String imported : info.imports) {
            if (imported.endsWith(".*")) {
                String candidate = imported.substring(0, imported.length() - 2) + "." + type;
                if (classes.containsKey(candidate)) {
                    return candidate;
                }
            }
        }
        return info.pkg.isEmpty() ? type : info.pkg + "." + type;
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    /**
     * Removes comments and string/char literal contents while preserving newlines so regex
     * scanning only sees executable Java declarations and references.
     */
    private static String stripNoise(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int length = source.length();
        int i = 0;
        while (i < length) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < length && source.charAt(i + 1) == '/') {
                while (i < length && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < length && source.charAt(i + 1) == '*') {
                out.append(' ');
                i += 2;
                while (i < length
                        && !(source.charAt(i) == '*'
                                && i + 1 < length
                                && source.charAt(i + 1) == '/')) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < length) {
                    out.append(' ');
                    i += 2;
                }
                continue;
            }
            if (c == '"'
                    && i + 2 < length
                    && source.charAt(i + 1) == '"'
                    && source.charAt(i + 2) == '"') {
                out.append("   ");
                i += 3;
                while (i < length) {
                    if (source.charAt(i) == '\\' && i + 1 < length) {
                        out.append(source.charAt(i + 1) == '\n' ? " \n" : "  ");
                        i += 2;
                        continue;
                    }
                    if (source.charAt(i) == '"'
                            && i + 2 < length
                            && source.charAt(i + 1) == '"'
                            && source.charAt(i + 2) == '"') {
                        out.append("   ");
                        i += 3;
                        break;
                    }
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                char quote = c;
                out.append(' ');
                i++;
                while (i < length) {
                    char inner = source.charAt(i);
                    if (inner == '\\' && i + 1 < length) {
                        out.append(source.charAt(i + 1) == '\n' ? " \n" : "  ");
                        i += 2;
                        continue;
                    }
                    if (inner == quote) {
                        out.append(' ');
                        i++;
                        break;
                    }
                    out.append(inner == '\n' ? '\n' : ' ');
                    i++;
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static Path sourceRoot() {
        File current = new File("").getAbsoluteFile();
        while (current != null) {
            if (new File(current, "proguard-rules.pro").isFile()
                    && new File(current, "src/main/java").isDirectory()) {
                Path root = new File(current, "src/main/java/com/nexachat").toPath();
                assertTrue("Missing main source tree " + root, Files.isDirectory(root));
                return root;
            }
            current = current.getParentFile();
        }
        throw new IllegalStateException(
                "Could not locate the Android app module (proguard-rules.pro + src/main/java)");
    }

    private static final class ClassInfo {
        private final String fqn;
        private final String pkg;
        private final List<String> imports;
        private final String extendsType;
        private final String source;

        private ClassInfo(
                String fqn, String pkg, List<String> imports, String extendsType, String source) {
            this.fqn = fqn;
            this.pkg = pkg;
            this.imports = imports;
            this.extendsType = extendsType;
            this.source = source;
        }
    }

    private static final class UiScan {
        private final int uiClassCount;
        private final Set<String> dataLayerInjections;

        private UiScan(int uiClassCount, Set<String> dataLayerInjections) {
            this.uiClassCount = uiClassCount;
            this.dataLayerInjections = dataLayerInjections;
        }
    }

    private static final class ViewModelScan {
        private final int scannedCount;
        private final Map<String, String> networkDtoConsumers;

        private ViewModelScan(int scannedCount, Map<String, String> networkDtoConsumers) {
            this.scannedCount = scannedCount;
            this.networkDtoConsumers = networkDtoConsumers;
        }
    }
}
