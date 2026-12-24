package com.nexachat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Regression contract for cold-start deferrals introduced in the startup performance wave. */
public final class AndroidStartupContractTest {

    @Test
    public void themeIsAppliedBeforeActivityCallbacksAndNonCriticalInitLeavesMain() throws Exception {
        String app = read("src/main/java/com/nexachat/NexaChatApp.java");
        int theme = app.indexOf(
                "AppCompatDelegate.setDefaultNightMode(ThemeMapper.nightMode(settings.currentThemeMode()))");
        int callbacks = app.indexOf("registerActivityLifecycleCallbacks(notificationVisibility)");
        int crashReporter = app.indexOf("CrashReporter.install(this)");
        int observer = app.indexOf("new CallNotificationObserver(this, callManager).start()");

        assertTrue("theme choice must stay synchronous in Application.onCreate", theme >= 0);
        assertTrue("activity visibility callback registration must be preserved", callbacks > theme);
        assertTrue("crash handler must stay installed early for startup crashes", crashReporter > callbacks);
        assertTrue("call notification observer must start before foreground work", observer > crashReporter);
        assertTrue("channel label refresh must run on the startup executor, not main",
                app.contains("startupExecutor.execute(() -> NotificationChannelLabels.refreshAll(this))"));
        assertFalse("onCreate must not call channel label refresh directly on main",
                app.contains("\n        NotificationChannelLabels.refreshAll(this);"));
        assertFalse("NexaChatApp must not configure osmdroid synchronously during startup",
                app.contains("org.osmdroid") || app.contains("configureMapTiles"));
    }

    @Test
    public void mapConfigurationIsAppliedLazilyBeforeMapUse() throws Exception {
        String config = read("src/main/java/com/nexachat/feature/chat/map/model/MapTileConfiguration.java");
        assertTrue(config.contains("public static void ensureConfigured"));
        assertTrue(config.contains("setUserAgentValue"));
        assertTrue(config.contains("OSM_TILE_DIRECTORY_NAME"));
        assertTrue(config.contains("setTileFileSystemCacheMaxBytes"));

        String viewer = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationViewerDialog.java");
        assertTrue(viewer.indexOf("MapTileConfiguration.ensureConfigured")
                < viewer.indexOf("DialogLocationViewerBinding.inflate"));
        String picker = read("src/main/java/com/nexachat/feature/chat/map/ui/LocationPickerDialog.java");
        assertTrue(picker.indexOf("MapTileConfiguration.ensureConfigured")
                < picker.indexOf("DialogLocationPickerBinding.inflate"));
        String thumbnails = read("src/main/java/com/nexachat/feature/chat/map/service/LocationThumbnailLoader.java");
        assertTrue(thumbnails.contains("MapTileConfiguration.ensureConfigured(context)"));
    }

    @Test
    public void callSignalingAndEphemeralSubscriptionsStartExplicitly() throws Exception {
        String callManager = read("src/main/java/com/nexachat/call/core/CallManager.java");
        int constructorStart = callManager.indexOf("this.mainHandler =");
        int startSignaling = callManager.indexOf("public void startSignaling()");
        int ensureSignaling = callManager.indexOf("private void ensureSignalingStarted()");
        assertTrue(constructorStart >= 0 && startSignaling > constructorStart && ensureSignaling > startSignaling);
        String constructor = callManager.substring(constructorStart, startSignaling);
        assertFalse("CallManager constructor must not start signaling",
                constructor.contains("signaling.start("));
        assertTrue("explicit start is idempotent and guard-flag based",
                callManager.substring(ensureSignaling).contains("if (signalingStarted || closed) return;"));
        assertTrue("call use starts signaling on demand",
                callManager.substring(ensureSignaling).contains("ensureSignalingStarted();"));

        String app = read("src/main/java/com/nexachat/NexaChatApp.java");
        String onStart = between(app, "public void onStart", "public void onStop");
        assertTrue(onStart.contains("callManager.startSignaling()"));
        String callModule = read("src/main/java/com/nexachat/di/CallModule.java");
        assertTrue(callModule.contains("manager.startSignaling()"));

        String router = read("src/main/java/com/nexachat/core/realtime/ephemeral/EphemeralStateRouter.java");
        int routerConstructor = router.indexOf("public EphemeralStateRouter(");
        int subscribeIfNeeded = router.indexOf("private void subscribeIfNeeded()");
        assertTrue(routerConstructor >= 0 && subscribeIfNeeded > routerConstructor);
        assertFalse("EphemeralStateRouter constructor must not subscribe to streams",
                router.substring(routerConstructor, subscribeIfNeeded).contains(".subscribe("));
        String onForeground = between(router, "public synchronized void onAppForeground", "public synchronized void onAppBackground");
        assertTrue(onForeground.contains("subscribeIfNeeded()"));
        String onBackground = between(router, "public synchronized void onAppBackground", "public synchronized void setPresenceObservers");
        assertTrue(onBackground.contains("subscriptions.clear()"));
        assertTrue(onBackground.contains("subscribed = false"));
    }

    @Test
    public void databaseUnsealAndHelperCreationAreDeferredOffInjectionThread() throws Exception {
        String module = read("src/main/java/com/nexachat/core/database/support/DatabaseModule.java");
        assertTrue(module.contains("DatabaseEncryption.lazyEncryptedFactory("));
        assertFalse("DatabaseModule must not unseal the passphrase during provider construction",
                module.contains(".passphrase()"));

        String encryption = read("src/main/java/com/nexachat/core/database/support/DatabaseEncryption.java");
        assertTrue(encryption.contains("public static SupportSQLiteOpenHelper.Factory lazyEncryptedFactory("));
        assertTrue(encryption.contains("new LazySupportSQLiteOpenHelper("));
        assertTrue(encryption.contains("passphraseSupplier.get()"));

        String lazy = read("src/main/java/com/nexachat/core/database/support/LazySupportSQLiteOpenHelper.java");
        assertTrue(lazy.contains("class LazySupportSQLiteOpenHelper implements SupportSQLiteOpenHelper"));
        assertTrue(lazy.contains("delegateFactory.create()"));
        assertTrue(lazy.contains("writeAheadLoggingEnabled != null"));

        String app = read("src/main/java/com/nexachat/NexaChatApp.java");
        assertTrue(app.contains("Provider<StreakCheckInCoordinator>"));
        assertTrue(app.contains("streakCheckIn.get().onAppForeground()"));
        String callModule = read("src/main/java/com/nexachat/di/CallModule.java");
        assertTrue(callModule.contains("Provider<ConversationDao> conversationDao"));
        String resolver = read("src/main/java/com/nexachat/call/core/RoomCallPeerNameResolver.java");
        assertTrue(resolver.contains("Provider<ConversationDao> conversationDao"));
        String cleaner = read("src/main/java/com/nexachat/data/support/AccountDataCleaner.java");
        assertTrue(cleaner.contains("Provider<AppDatabase> databaseProvider"));
        String cipher = read("src/main/java/com/nexachat/core/storage/AesGcmTokenCipher.java");
        assertTrue(cipher.contains("new AndroidKeyStoreOperations()"));
        assertFalse("AesGcmTokenCipher constructor must not load AndroidKeyStore eagerly",
                cipher.substring(cipher.indexOf("public AesGcmTokenCipher()"),
                        cipher.indexOf("AesGcmTokenCipher(@NonNull KeyStoreOperations"))
                        .contains("KeyStore.getInstance"));
    }

    @Test
    public void workManagerUsesOnDemandInitializationWhileFirebaseStaysEager() throws Exception {
        String app = read("src/main/java/com/nexachat/NexaChatApp.java");
        assertTrue(app.contains("implements Configuration.Provider"));
        assertTrue(app.contains("public Configuration getWorkManagerConfiguration()"));
        assertTrue(app.contains("return new Configuration.Builder().build();"));

        String manifest = read("src/main/AndroidManifest.xml");
        int initializerProvider = manifest.indexOf("androidx.startup.InitializationProvider");
        int workMeta = manifest.indexOf("androidx.work.WorkManagerInitializer");
        int remove = manifest.indexOf("tools:node=\"remove\"", workMeta);
        assertTrue("WorkManagerInitializer must be removed from AndroidX Startup", initializerProvider >= 0 && workMeta > initializerProvider);
        assertTrue("WorkManagerInitializer removal must use tools:node=remove", remove > workMeta);
        assertFalse("FirebaseInitProvider must not be disabled", manifest.contains("FirebaseInitProvider"));
        assertTrue("Firebase messaging service must stay registered",
                manifest.contains(".notification.service.NexaFirebaseMessagingService"));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("missing marker " + start, from >= 0);
        assertTrue("missing marker " + end, to > from);
        return source.substring(from, to);
    }

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android").resolve(relative);
        }
        assertTrue("missing source " + source, Files.exists(source));
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}
