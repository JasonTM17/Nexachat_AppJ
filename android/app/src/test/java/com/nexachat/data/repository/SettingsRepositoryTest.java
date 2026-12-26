package com.nexachat.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.SharedPreferences;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.dto.UpdateUserSettingsRequest;
import com.nexachat.core.network.dto.UserSettingsDto;
import com.nexachat.core.storage.TokenStore;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.model.ThemeMode;
import com.nexachat.data.support.SessionOperationTracker;
/**
 * Theme persistence (device-level) and the optimistic presence toggle
 * (account-level, reverted on failure, reset on logout).
 */
public final class SettingsRepositoryTest {

    private static final SessionBoundRequest SESSION = new SessionBoundRequest(7);
    private final TokenRefresher tokenRefresher = mock(TokenRefresher.class);
    private final UserApi userApi = mock(UserApi.class);
    private final TokenStore tokenStore = mock(TokenStore.class);
    private final SessionEvents sessionEvents = mock(SessionEvents.class);
    private final SessionOperationTracker sessionOperations = new SessionOperationTracker();
    private final PublishProcessor<SessionEvents.Event> sessionSignals = PublishProcessor.create();
    private final BehaviorProcessor<Boolean> hasSession = BehaviorProcessor.createDefault(false);

    private SettingsRepository repository;

    @After
    public void tearDown() {
        if (repository != null) {
            repository.close();
        }
    }

    private void build(Map<String, String> store) {
        build(store, new HashMap<>());
    }

    private void build(Map<String, String> store, Map<String, Boolean> bools) {
        build(store, bools, new HashMap<>());
    }

    private void build(
            Map<String, String> store, Map<String, Boolean> bools, Map<String, Long> longs) {
        when(tokenStore.getHasValidRefresh()).thenReturn(hasSession.hide());
        when(tokenRefresher.sessionEpoch()).thenReturn(SESSION.epoch());
        when(sessionEvents.getEvents()).thenReturn(sessionSignals);
        repository = new SettingsRepository(
                fakeContext(store, bools, longs), userApi, tokenStore, sessionEvents, sessionOperations, tokenRefresher);
    }

    @Test
    public void notificationPermissionPromptIsCooldownTracked() {
        Map<String, Long> longs = new HashMap<>();
        build(new HashMap<>(), new HashMap<>(), longs);

        // Never prompted: the inbox entry may ask.
        assertEquals(true, repository.shouldPromptNotificationPermission());

        // A prompt (even a denied one) starts the cooldown clock.
        repository.recordNotificationPermissionPrompt();
        assertEquals(false, repository.shouldPromptNotificationPermission());
        assertEquals(false, repository.shouldPromptNotificationPermission());
        assertTrue(longs.get("notification_permission_prompted_at") > 0L);

        // Once the cooldown window passes, the polite re-ask is allowed again.
        longs.put("notification_permission_prompted_at",
                System.currentTimeMillis() - 4L * 24L * 60L * 60L * 1000L);
        assertEquals(true, repository.shouldPromptNotificationPermission());
    }

    @Test
    public void fullScreenIntentPromptIsCooldownTracked() {
        Map<String, Long> longs = new HashMap<>();
        build(new HashMap<>(), new HashMap<>(), longs);

        assertEquals(true, repository.shouldPromptFullScreenIntent());
        repository.recordFullScreenIntentPrompt();
        assertEquals(false, repository.shouldPromptFullScreenIntent());
        assertTrue(longs.get("full_screen_intent_prompted_at") > 0L);

        longs.put("full_screen_intent_prompted_at",
                System.currentTimeMillis() - 8L * 24L * 60L * 60L * 1000L);
        assertEquals(true, repository.shouldPromptFullScreenIntent());
    }

    @Test
    public void amoledBlackDefaultsToOffAndPersistsSelection() {        Map<String, Boolean> bools = new HashMap<>();
        build(new HashMap<>(), bools);
        assertEquals(false, repository.getAmoledBlack().blockingFirst());
        assertEquals(false, repository.isAmoledBlack());

        repository.setAmoledBlack(true);

        assertEquals(true, repository.getAmoledBlack().blockingFirst());
        assertEquals(true, repository.isAmoledBlack());
        assertEquals(true, bools.get("amoled_black"));

        repository.setAmoledBlack(false);
        assertEquals(false, bools.get("amoled_black"));
        assertEquals(false, repository.isAmoledBlack());
    }

    @Test
    public void amoledBlackIsRestoredFromLastStoredValue() {
        build(new HashMap<>(), new HashMap<>(Map.of("amoled_black", true)));

        assertEquals(true, repository.getAmoledBlack().blockingFirst());
        assertEquals(true, repository.isAmoledBlack());
    }

    @Test
    public void themeDefaultsToLightAndPersistsSelectedMode() {
        Map<String, String> store = new HashMap<>();
        build(store);
        assertEquals(ThemeMode.LIGHT, repository.getThemeMode().blockingFirst());
        assertEquals(ThemeMode.LIGHT, repository.currentThemeMode());
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromName("unknown"));

        repository.setThemeMode(ThemeMode.DARK);

        assertEquals(ThemeMode.DARK, repository.getThemeMode().blockingFirst());
        assertEquals("DARK", store.get("theme_mode_v2"));

        repository.setThemeMode(ThemeMode.LIGHT);
        assertEquals("LIGHT", store.get("theme_mode_v2"));
    }

    @Test
    public void upgradeStartsLightAndKeepsThePreviousSettingIntact() {
        Map<String, String> store = new HashMap<>(Map.of("theme_mode", "DARK"));
        build(store);
        assertEquals(ThemeMode.LIGHT, repository.currentThemeMode());
        assertEquals("DARK", store.get("theme_mode"));
    }

    @Test
    public void explicitSystemChoiceSurvivesRestart() {
        build(new HashMap<>(Map.of("theme_mode_v2", "SYSTEM")));
        assertEquals(ThemeMode.SYSTEM, repository.currentThemeMode());
        assertEquals(ThemeMode.SYSTEM, repository.getThemeMode().blockingFirst());
    }

    @Test
    public void themeIsRestoredFromLastStoredValue() {
        build(new HashMap<>(Map.of("theme_mode_v2", "DARK")));

        assertEquals(ThemeMode.DARK, repository.getThemeMode().blockingFirst());
    }

    @Test
    public void accentFollowsDevicePreferencesAndPreservesExplicitBubbleChoice() {
        Map<String, String> store = new HashMap<>();
        build(store);
        assertEquals(ChatColor.PLUM, repository.currentAppColor());
        repository.setAppColor(ChatColor.BLUE);
        assertEquals("BLUE", store.get("app_color"));
        assertEquals(ChatColor.BLUE, repository.getChatColor().blockingFirst());
        repository.setChatColor(ChatColor.AMBER);
        repository.setAppColor(ChatColor.GREEN);
        assertEquals(ChatColor.AMBER, repository.getChatColor().blockingFirst());
        assertEquals(ChatColor.GREEN, repository.currentAppColor());
    }

    @Test
    public void invalidAccentFallsBackToPlumAndRetainsSeparateBubbles() {
        build(new HashMap<>(Map.of("app_color", "UNKNOWN", "chat_color", "TEAL")));
        assertEquals(ChatColor.PLUM, repository.currentAppColor());
        assertEquals(ChatColor.TEAL, repository.getChatColor().blockingFirst());
    }

    @Test
    public void accentRestoresAcrossColdStart() {
        build(new HashMap<>(Map.of("app_color", "SLATE")));
        assertEquals(ChatColor.SLATE, repository.currentAppColor());
        assertEquals(ChatColor.SLATE, repository.getChatColor().blockingFirst());
    }

    @Test
    public void conversationChoicesArePrivateAndSurviveRestartUntilNewActivity() {
        Map<String, String> strings = new HashMap<>();
        Map<String, Long> longs = new HashMap<>();
        build(strings, new HashMap<>(), longs);
        repository.setChatColor(ChatColor.ROSE);
        repository.setConversationColor("a", "g:1", ChatColor.TEAL);
        repository.removeFromLocalInbox("a", "g:1", 7);
        repository.close();
        build(strings, new HashMap<>(), longs);
        assertEquals(ChatColor.TEAL, repository.conversationColor("a", "g:1"));
        assertEquals(ChatColor.ROSE, repository.getChatColor().blockingFirst());
        assertEquals(null, repository.conversationColor("a:g", "1"));
        assertTrue(repository.hiddenFromLocalInbox("a", "g:1", 7));
        assertEquals(false, repository.hiddenFromLocalInbox("b", "g:1", 7));
        assertEquals(false, repository.hiddenFromLocalInbox("a", "g:2", 7));
        assertEquals(false, repository.hiddenFromLocalInbox("a", "g:1", 8));
        assertEquals(false, repository.hiddenFromLocalInbox("a", "g:1", 7));
        repository.removeFromLocalInbox("a", "g:1", 7);
        repository.restoreToLocalInbox("a", "g:1");
        assertEquals(false, repository.hiddenFromLocalInbox("a", "g:1", 7));
        repository.setConversationColor("a", "g:1", null);
        assertEquals(null, repository.conversationColor("a", "g:1"));
    }

    @Test
    public void chatColorDefaultsToPlumAndPersistsSelection() {
        Map<String, String> store = new HashMap<>();
        build(store);
        assertEquals(ChatColor.PLUM, repository.getChatColor().blockingFirst());

        repository.setChatColor(ChatColor.TEAL);

        assertEquals(ChatColor.TEAL, repository.getChatColor().blockingFirst());
        assertEquals("TEAL", store.get("chat_color"));

        repository.setChatColor(ChatColor.SLATE);
        assertEquals("SLATE", store.get("chat_color"));
    }

    @Test
    public void chatColorIsRestoredFromLastStoredValue() {
        build(new HashMap<>(Map.of("chat_color", "ROSE")));

        assertEquals(ChatColor.ROSE, repository.getChatColor().blockingFirst());
    }

    @Test
    public void chatColorSurvivesLogoutLikeTheTheme() {
        build(new HashMap<>());
        repository.setChatColor(ChatColor.GREEN);

        sessionSignals.onNext(SessionEvents.Event.LoggedOut.INSTANCE);

        assertEquals(ChatColor.GREEN, repository.getChatColor().blockingFirst());
    }

    @Test
    public void unknownStoredChatColorFallsBackToPlum() {
        build(new HashMap<>(Map.of("chat_color", "chartreuse")));

        assertEquals(ChatColor.PLUM, repository.getChatColor().blockingFirst());
    }

    @Test
    public void setShowPresenceAppliesOptimisticallyThenAcceptsServerValue() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> updateCall = mock(Call.class);
        when(userApi.updateSettings(new UpdateUserSettingsRequest(false), SESSION)).thenReturn(updateCall);
        when(updateCall.execute()).thenReturn(Response.success(new UserSettingsDto(false)));

        Result<?> result = await(repository.setShowPresence(false).test());

        assertTrue(result instanceof Result.Success<?>);
        assertEquals(false, repository.getShowPresence().blockingFirst());
        verify(userApi, times(1)).updateSettings(new UpdateUserSettingsRequest(false), SESSION);
    }

    @Test
    public void rejectedPresenceToggleRevertsToPreviousValue() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> updateCall = mock(Call.class);
        when(userApi.updateSettings(any(UpdateUserSettingsRequest.class), eq(SESSION))).thenReturn(updateCall);
        when(updateCall.execute()).thenReturn(Response.error(
                429, okhttp3.ResponseBody.create(null, "")));

        Result<?> result = await(repository.setShowPresence(false).test());

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(true, repository.getShowPresence().blockingFirst());
    }

    @Test
    public void refreshSettingsLoadsServerFlagOnceSessionExists() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> settingsCall = mock(Call.class);
        when(userApi.getSettings(SESSION)).thenReturn(settingsCall);
        when(settingsCall.execute()).thenReturn(Response.success(new UserSettingsDto(false)));
        TestObserver<Boolean> becameHidden = repository.getShowPresence()
                .filter(value -> !value)
                .firstOrError()
                .test();

        hasSession.onNext(true);

        becameHidden.awaitDone(5, TimeUnit.SECONDS).assertNoErrors().assertValue(false);
        verify(userApi, times(1)).getSettings(SESSION);
    }

    @Test
    public void sessionAvailableLoadsSettingsAfterTokenPersistenceBeforeActivation() throws Exception {
        long loginBoundary = sessionOperations.invalidate();
        build(new HashMap<>());
        Call<UserSettingsDto> settingsCall = mock(Call.class);
        when(userApi.getSettings(SESSION)).thenReturn(settingsCall);
        when(settingsCall.execute()).thenReturn(Response.success(new UserSettingsDto(false, false)));
        TestObserver<Boolean> becameHidden = repository.getShowSeen()
                .filter(value -> !value).firstOrError().test();

        hasSession.onNext(true);
        verify(userApi, never()).getSettings(SESSION);
        assertTrue(sessionOperations.activate(loginBoundary));
        sessionSignals.onNext(SessionEvents.Event.SessionAvailable.INSTANCE);
        becameHidden.awaitDone(5, TimeUnit.SECONDS).assertNoErrors().assertValue(false);
        sessionSignals.onNext(SessionEvents.Event.SessionAvailable.INSTANCE);
        verify(userApi, times(1)).getSettings(SESSION);
    }

    @Test
    public void logoutResetsPrivacyFlagToPermissiveDefault() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> settingsCall = mock(Call.class);
        when(userApi.getSettings(SESSION)).thenReturn(settingsCall);
        when(settingsCall.execute()).thenReturn(Response.success(new UserSettingsDto(false)));
        await(repository.refreshSettings().test());
        assertEquals(false, repository.getShowPresence().blockingFirst());

        sessionSignals.onNext(SessionEvents.Event.LoggedOut.INSTANCE);

        assertEquals(true, repository.getShowPresence().blockingFirst());
    }

    @Test
    public void setShowSeenAppliesOptimisticallyThenAcceptsServerValue() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> updateCall = mock(Call.class);
        when(userApi.updateSettings(new UpdateUserSettingsRequest(null, false), SESSION)).thenReturn(updateCall);
        when(updateCall.execute()).thenReturn(Response.success(new UserSettingsDto(true, false)));

        Result<?> result = await(repository.setShowSeen(false).test());

        assertTrue(result instanceof Result.Success<?>);
        assertEquals(false, repository.getShowSeen().blockingFirst());
        verify(userApi, times(1)).updateSettings(new UpdateUserSettingsRequest(null, false), SESSION);
    }

    @Test
    public void rejectedSeenToggleRevertsToPreviousValue() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> updateCall = mock(Call.class);
        when(userApi.updateSettings(any(UpdateUserSettingsRequest.class), eq(SESSION))).thenReturn(updateCall);
        when(updateCall.execute()).thenReturn(Response.error(
                429, okhttp3.ResponseBody.create(null, "")));

        Result<?> result = await(repository.setShowSeen(false).test());

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(true, repository.getShowSeen().blockingFirst());
    }

    @Test
    public void refreshSettingsLoadsServerSeenFlagOnceSessionExists() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> settingsCall = mock(Call.class);
        when(userApi.getSettings(SESSION)).thenReturn(settingsCall);
        when(settingsCall.execute()).thenReturn(Response.success(new UserSettingsDto(true, false)));
        TestObserver<Boolean> becameHidden = repository.getShowSeen()
                .filter(value -> !value)
                .firstOrError()
                .test();

        hasSession.onNext(true);

        becameHidden.awaitDone(5, TimeUnit.SECONDS).assertNoErrors().assertValue(false);
        verify(userApi, times(1)).getSettings(SESSION);
    }

    @Test
    public void logoutResetsSeenPrivacyFlagToPermissiveDefault() throws Exception {
        build(new HashMap<>());
        Call<UserSettingsDto> settingsCall = mock(Call.class);
        when(userApi.getSettings(SESSION)).thenReturn(settingsCall);
        when(settingsCall.execute()).thenReturn(Response.success(new UserSettingsDto(true, false)));
        await(repository.refreshSettings().test());
        assertEquals(false, repository.getShowSeen().blockingFirst());

        sessionSignals.onNext(SessionEvents.Event.LoggedOut.INSTANCE);

        assertEquals(true, repository.getShowSeen().blockingFirst());
    }

    @Test
    public void saveCreatedByPreviousAccountCannotUseTheNextSession() {
        build(new HashMap<>());
        var queuedSave = repository.setShowPresence(false);

        long nextBoundary = sessionOperations.invalidate();
        sessionSignals.onNext(SessionEvents.Event.LoggedOut.INSTANCE);
        when(tokenRefresher.sessionEpoch()).thenReturn(SESSION.epoch() + 1);
        assertTrue(sessionOperations.activate(nextBoundary));

        assertEquals(Result.failure(com.nexachat.core.common.ApiError.SessionExpired.INSTANCE),
                queuedSave.blockingGet());
        verify(userApi, never()).updateSettings(any(), any());
        assertEquals(true, repository.getShowPresence().blockingFirst());
    }

    @Test
    public void staleRefreshDoesNotOverwriteConfirmedPresenceChange() throws Exception {
        build(new HashMap<>());
        CountDownLatch refreshStarted = new CountDownLatch(1);
        CountDownLatch releaseRefresh = new CountDownLatch(1);
        Call<UserSettingsDto> refreshCall = delayedSettings(
                refreshStarted, releaseRefresh, new UserSettingsDto(true));
        when(userApi.getSettings(SESSION)).thenReturn(refreshCall);
        Call<UserSettingsDto> saveCall = mock(Call.class);
        when(userApi.updateSettings(new UpdateUserSettingsRequest(false), SESSION)).thenReturn(saveCall);
        when(saveCall.execute()).thenReturn(Response.success(new UserSettingsDto(false)));

        var refresh = repository.refreshSettings().test();
        try {
            assertTrue("Refresh did not start", refreshStarted.await(5, TimeUnit.SECONDS));
            assertTrue(await(repository.setShowPresence(false).test()) instanceof Result.Success<?>);
            assertEquals(false, repository.getShowPresence().blockingFirst());
        } finally {
            releaseRefresh.countDown();
        }

        assertTrue(await(refresh) instanceof Result.Success<?>);
        assertEquals(false, repository.getShowPresence().blockingFirst());
    }

    @Test
    public void secondSeenChangeDoesNotSendWhileFirstWriteIsInFlight() throws Exception {
        build(new HashMap<>());
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        Call<UserSettingsDto> firstCall = delayedSettings(
                firstStarted, releaseFirst, new UserSettingsDto(true, false));
        when(userApi.updateSettings(new UpdateUserSettingsRequest(null, false), SESSION)).thenReturn(firstCall);
        Call<UserSettingsDto> secondCall = mock(Call.class);
        when(userApi.updateSettings(new UpdateUserSettingsRequest(null, true), SESSION)).thenReturn(secondCall);
        when(secondCall.execute()).thenReturn(Response.success(new UserSettingsDto(true, true)));

        var first = repository.setShowSeen(false).test();
        try {
            assertTrue("First write did not start", firstStarted.await(5, TimeUnit.SECONDS));
            Result<?> second = await(repository.setShowSeen(true).test());
            verify(secondCall, never()).execute();
            assertTrue(second instanceof Result.Failure<?>);
        } finally {
            releaseFirst.countDown();
        }

        assertTrue(await(first) instanceof Result.Success<?>);
        assertEquals(false, repository.getShowSeen().blockingFirst());
    }

    @Test
    public void emailNotificationsDefaultOffPersistOptimisticallyAndRollBackOnFailure() throws Exception {
        build(new HashMap<>());
        assertEquals(false, repository.getEmailNotifications().blockingFirst());

        Call<UserSettingsDto> refreshCall = mock(Call.class);
        when(userApi.getSettings(SESSION)).thenReturn(refreshCall);
        when(refreshCall.execute()).thenReturn(Response.success(
                new UserSettingsDto(true, true, null, false, false, true)));
        assertTrue(await(repository.refreshSettings().test()) instanceof Result.Success<?>);
        assertEquals(true, repository.getEmailNotifications().blockingFirst());

        Call<UserSettingsDto> failCall = mock(Call.class);
        when(userApi.updateSettings(UpdateUserSettingsRequest.emailNotifications(false), SESSION))
                .thenReturn(failCall);
        when(failCall.execute()).thenThrow(new IOException("offline"));
        assertTrue(await(repository.setEmailNotifications(false).test()) instanceof Result.Failure<?>);
        assertEquals(true, repository.getEmailNotifications().blockingFirst());

        Call<UserSettingsDto> saveOffCall = mock(Call.class);
        when(userApi.updateSettings(UpdateUserSettingsRequest.emailNotifications(false), SESSION))
                .thenReturn(saveOffCall);
        when(saveOffCall.execute()).thenReturn(Response.success(
                new UserSettingsDto(true, true, null, false, false, false)));
        assertTrue(await(repository.setEmailNotifications(false).test()) instanceof Result.Success<?>);
        assertEquals(false, repository.getEmailNotifications().blockingFirst());
    }

    private static Call<UserSettingsDto> delayedSettings(
            CountDownLatch started, CountDownLatch release, UserSettingsDto response) throws IOException {
        Call<UserSettingsDto> call = mock(Call.class);
        when(call.execute()).thenAnswer(invocation -> {
            started.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) {
                throw new IOException("Fixture response was not released");
            }
            return Response.success(response);
        });
        return call;
    }

    private Context fakeContext(
            Map<String, String> store, Map<String, Boolean> bools, Map<String, Long> longs) {
        SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class);
        when(editor.putString(anyString(), nullable(String.class))).thenAnswer(invocation -> {
            store.put(invocation.getArgument(0), invocation.getArgument(1));
            return editor;
        });
        when(editor.putBoolean(anyString(), anyBoolean())).thenAnswer(invocation -> {
            bools.put(invocation.getArgument(0), invocation.getArgument(1));
            return editor;
        });
        when(editor.putLong(anyString(), anyLong())).thenAnswer(invocation -> {
            longs.put(invocation.getArgument(0), invocation.getArgument(1));
            return editor;
        });
        when(editor.remove(anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            store.remove(key);
            bools.remove(key);
            longs.remove(key);
            return editor;
        });
        doNothing().when(editor).apply();

        SharedPreferences prefs = mock(SharedPreferences.class);
        when(prefs.getString(anyString(), nullable(String.class))).thenAnswer(invocation -> {
            String stored = store.get(invocation.getArgument(0));
            return stored != null ? stored : invocation.getArgument(1);
        });
        when(prefs.getBoolean(anyString(), anyBoolean())).thenAnswer(invocation -> {
            Boolean stored = bools.get(invocation.getArgument(0));
            return stored != null ? stored : invocation.getArgument(1);
        });
        when(prefs.getLong(anyString(), anyLong())).thenAnswer(invocation -> {
            Long stored = longs.get(invocation.getArgument(0));
            return stored != null ? stored : invocation.getArgument(1);
        });
        when(prefs.edit()).thenReturn(editor);

        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        when(context.getSharedPreferences(anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(prefs);
        return context;
    }

    private static Result<?> await(TestObserver<? extends Result<?>> observer) {
        observer.awaitDone(5, TimeUnit.SECONDS).assertNoErrors();
        return observer.values().get(0);
    }
}
