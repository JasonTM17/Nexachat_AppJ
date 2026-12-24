package com.nexachat.feature.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.CompoundButton;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.MainActivity;
import com.nexachat.R;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.summary.api.AiConsentApi;
import com.nexachat.summary.repository.AiConsentRepository;
import com.nexachat.summary.dto.AiSummaryConsentRequest;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.feature.profile.ui.ProfileFragment;
/**
 * The privacy switches render repository state, so a view-state restore must never
 * replay their listeners: same-value writes are deduplicated before the network, which
 * leaves only the invocation to observe. ProfileViewModel queues one disposable per
 * write call and AiConsentRepository bumps a generation once per refresh or update;
 * the consent prompt is detected by its title in the active window.
 */
@RunWith(AndroidJUnit4.class)
public final class ProfilePrivacySwitchRestoreInstrumentedTest {

    private static final long SETTLE_MS = 5_000;
    private static final long DIALOG_GRACE_MS = 1_000;
    private AiConsentRepository fixtureRepository;
    private AiConsentApi originalConsentApi;

    @After
    public void restoreConsentApi() {
        if (fixtureRepository != null) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    setConsentApi(fixtureRepository, originalConsentApi));
        }
    }

    @Test
    public void recreatedProfileDoesNotWriteBackRestoredSwitchState() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            ProfileFragment profile = openProfile(scenario);
            seedRepositoryState(scenario, profile);
            awaitSwitchStates(scenario, profile, true);
            int writesBefore = pendingPrivacyWrites(scenario, profile);
            long consentMarksBefore = consentGenerations(scenario, profile);

            scenario.recreate();
            ProfileFragment restored = awaitPrimaryProfile(scenario);

            awaitSwitchStates(scenario, restored, true);
            assertEquals("View restoration must not replay presence/seen writes",
                    writesBefore, pendingPrivacyWrites(scenario, restored));
            assertEquals("A recreated view refreshes consent once and never writes",
                    consentMarksBefore + 1, consentGenerations(scenario, restored));
            assertNoConsentDialog();
        }
    }

    @Test
    public void returningFromDeleteAccountDoesNotWriteBackRestoredSwitchState() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            ProfileFragment profile = openProfile(scenario);
            seedRepositoryState(scenario, profile);
            awaitSwitchStates(scenario, profile, true);
            int writesBefore = pendingPrivacyWrites(scenario, profile);
            long consentMarksBefore = consentGenerations(scenario, profile);

            navigate(scenario, R.id.deleteAccountFragment);
            navigateUp(scenario);
            ProfileFragment back = awaitPrimaryProfile(scenario);

            awaitSwitchStates(scenario, back, true);
            assertEquals("Back-stack view restoration must not replay presence/seen writes",
                    writesBefore, pendingPrivacyWrites(scenario, back));
            assertEquals("A returning view refreshes consent once and never writes",
                    consentMarksBefore + 1, consentGenerations(scenario, back));
            assertNoConsentDialog();
        }
    }

    @Test
    public void userToggleWritesExactlyOnce() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            ProfileFragment profile = openProfile(scenario);
            seedRepositoryState(scenario, profile);
            awaitSwitchStates(scenario, profile, true);

            int presenceBefore = pendingPrivacyWrites(scenario, profile);
            clickRow(scenario, profile, R.id.showPresenceRow);
            assertEquals("One presence toggle queues exactly one write",
                    presenceBefore + 1, pendingPrivacyWrites(scenario, profile));

            int seenBefore = pendingPrivacyWrites(scenario, profile);
            scenario.onActivity(activity -> assertTrue("Accessibility click was not handled",
                    profile.requireView().findViewById(R.id.showSeenRow).performAccessibilityAction(
                            AccessibilityNodeInfo.ACTION_CLICK, null)));
            assertEquals("One accessibility toggle queues exactly one write",
                    seenBefore + 1, pendingPrivacyWrites(scenario, profile));

            long consentBefore = consentGenerations(scenario, profile);
            clickRow(scenario, profile, R.id.aiConsentRow);
            assertEquals("Disabling consent issues exactly one consent update",
                    consentBefore + 1, consentGenerations(scenario, profile));
            awaitSwitchState(scenario, profile, R.id.aiSummaryConsent, false);
            await("disabling consent did not complete",
                    () -> readField(fixtureRepository, "activeCall") == null, SETTLE_MS);

            clickRow(scenario, profile, R.id.aiConsentRow);
            assertConsentDialogShown();
            dismissConsentDialog();
            assertEquals("Dismissing the consent prompt writes nothing",
                    consentBefore + 1, consentGenerations(scenario, profile));
        }
    }

    @Test
    public void replacementSessionDismissesTheOldViewsConsentDialog() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            ProfileFragment profile = openProfile(scenario);
            seedRepositoryState(scenario, profile);
            awaitSwitchStates(scenario, profile, true);
            clickRow(scenario, profile, R.id.aiConsentRow);
            awaitSwitchState(scenario, profile, R.id.aiSummaryConsent, false);
            await("disabling consent did not complete",
                    () -> readField(fixtureRepository, "activeCall") == null, SETTLE_MS);
            clickRow(scenario, profile, R.id.aiConsentRow);
            assertConsentDialogShown();

            scenario.onActivity(activity -> {
                Object refresher = readField(activity.getApplicationContext(), "tokenRefresher");
                SessionEvents events = readField(refresher, "sessionEvents");
                events.emitSessionAvailable();
            });
            await("replacement did not dismiss the earlier consent prompt",
                    () -> !consentDialogShowing(), SETTLE_MS);
            long replacementGeneration = consentGenerations(scenario, profile);
            clickRow(scenario, profile, R.id.aiConsentRow);
            assertNoConsentDialog();
            assertEquals("Old view must not start a consent request in the replacement session",
                    replacementGeneration, consentGenerations(scenario, profile));
        }
    }

    private static ProfileFragment openProfile(ActivityScenario<MainActivity> scenario) {
        navigate(scenario, R.id.profileFragment);
        return awaitPrimaryProfile(scenario);
    }

    private static void navigate(ActivityScenario<MainActivity> scenario, int destination) {
        scenario.onActivity(activity ->
                navHost(activity).getNavController().navigate(destination));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void navigateUp(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> {
            boolean popped = navHost(activity).getNavController().popBackStack();
            if (!popped) {
                throw new AssertionError("popBackStack returned false");
            }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static ProfileFragment awaitPrimaryProfile(ActivityScenario<MainActivity> scenario) {
        AtomicReference<ProfileFragment> found = new AtomicReference<>();
        await("the profile destination did not appear", () -> {
            scenario.onActivity(activity -> {
                Fragment current = navHost(activity).getChildFragmentManager()
                        .getPrimaryNavigationFragment();
                found.set(current instanceof ProfileFragment ? (ProfileFragment) current : null);
            });
            return found.get() != null;
        }, SETTLE_MS);
        return found.get();
    }

    private static NavHostFragment navHost(MainActivity activity) {
        NavHostFragment host = (NavHostFragment) activity.getSupportFragmentManager()
                .findFragmentById(R.id.nav_host);
        if (host == null) {
            throw new AssertionError("nav host missing");
        }
        return host;
    }

    /** The injected consent repository sits on the fragment; settings sits on the model. */
    private static AiConsentRepository consentRepository(ProfileFragment fragment) {
        return fragment.consentRepository;
    }

    private static SettingsRepository settingsRepository(ProfileFragment fragment) {
        return readField(viewModel(fragment), "settingsRepository");
    }

    private static Object viewModel(ProfileFragment fragment) {
        return readField(fragment, "viewModel");
    }

    /** Supplies consent settings across recreations without changing the active account. */
    private void seedRepositoryState(
            ActivityScenario<MainActivity> scenario, ProfileFragment fragment) {
        AiConsentApi consentFixture = fixtureConsentApi();
        scenario.onActivity(activity -> {
            fixtureRepository = consentRepository(fragment);
            originalConsentApi = readField(fixtureRepository, "api");
            setConsentApi(fixtureRepository, consentFixture);
            fixtureRepository.refresh(fixtureRepository.currentSession());
            SettingsRepository settings = settingsRepository(fragment);
            processor(readField(settings, "presence"), "value").onNext(Boolean.TRUE);
            processor(readField(settings, "seen"), "value").onNext(Boolean.TRUE);
        });
    }

    private static AiConsentApi fixtureConsentApi() {
        Moshi moshi = new Moshi.Builder().build();
        AtomicBoolean consent = new AtomicBoolean(true);
        OkHttpClient settingsClient = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            if (request.method().equals("PATCH")) {
                var body = request.body();
                if (body == null) throw new IOException("Missing consent update body");
                Buffer json = new Buffer();
                body.writeTo(json);
                AiSummaryConsentRequest update = moshi.adapter(AiSummaryConsentRequest.class)
                        .fromJson(json);
                if (update == null) throw new IOException("Missing consent update");
                consent.set(update.isAiSummaryConsent());
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body(ResponseBody.create("{\"aiSummaryConsent\":" + consent.get() + "}",
                            MediaType.get("application/json")))
                    .build();
        }).build();
        return new Retrofit.Builder().baseUrl("http://127.0.0.1/").client(settingsClient)
                .addConverterFactory(MoshiConverterFactory.create(moshi)).build()
                .create(AiConsentApi.class);
    }

    /** One disposable is queued per view-model write call; the count is the write seam. */
    private static int pendingPrivacyWrites(
            ActivityScenario<MainActivity> scenario, ProfileFragment fragment) {
        AtomicInteger writes = new AtomicInteger();
        scenario.onActivity(activity -> {
            CompositeDisposable disposables = readField(viewModel(fragment), "disposables");
            writes.set(disposables.size());
        });
        return writes.get();
    }

    /** The repository bumps its generation once per refresh and once per consent update. */
    private static long consentGenerations(
            ActivityScenario<MainActivity> scenario, ProfileFragment fragment) {
        AtomicReference<Long> generations = new AtomicReference<>();
        scenario.onActivity(activity -> {
            AtomicLong generation = readField(consentRepository(fragment), "generation");
            generations.set(generation.get());
        });
        return generations.get();
    }

    private static void awaitSwitchStates(
            ActivityScenario<MainActivity> scenario, ProfileFragment fragment, boolean expected) {
        awaitSwitchState(scenario, fragment, R.id.showPresence, expected);
        awaitSwitchState(scenario, fragment, R.id.showSeen, expected);
        awaitSwitchState(scenario, fragment, R.id.aiSummaryConsent, expected);
    }

    private static void awaitSwitchState(
            ActivityScenario<MainActivity> scenario, ProfileFragment fragment,
            int switchId, boolean expected) {
        AtomicBoolean matches = new AtomicBoolean();
        await("switch " + switchId + " did not settle to " + expected, () -> {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                View root = fragment.getView();
                matches.set(root != null && checked(root, switchId) == expected);
            });
            return matches.get();
        }, SETTLE_MS);
    }

    private static boolean checked(View root, int switchId) {
        return ((CompoundButton) root.findViewById(switchId)).isChecked();
    }

    private static void clickRow(
            ActivityScenario<MainActivity> scenario, ProfileFragment fragment, int rowId) {
        scenario.onActivity(activity -> assertTrue("row click was not handled",
                fragment.requireView().findViewById(rowId).performClick()));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void assertNoConsentDialog() {
        AtomicBoolean shown = new AtomicBoolean();
        long deadline = SystemClock.uptimeMillis() + DIALOG_GRACE_MS;
        while (SystemClock.uptimeMillis() < deadline && !shown.get()) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            shown.set(shown.get() || consentDialogShowing());
            SystemClock.sleep(50);
        }
        assertFalse("State restoration must not open the AI-consent dialog", shown.get());
    }

    private static void assertConsentDialogShown() {
        await("the AI-consent dialog did not appear",
                ProfilePrivacySwitchRestoreInstrumentedTest::consentDialogShowing, SETTLE_MS);
    }

    private static void dismissConsentDialog() {
        uiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        await("the AI-consent dialog did not dismiss",
                () -> !consentDialogShowing(), SETTLE_MS);
    }

    private static boolean consentDialogShowing() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String title = context.getString(R.string.dialog_ai_consent_title);
        UiAutomation automation = uiAutomation();
        AccessibilityServiceInfo service = automation.getServiceInfo();
        if ((service.flags & AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
            service.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(service);
        }
        for (AccessibilityWindowInfo window : automation.getWindows()) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                    && windowHasDialogTitle(window.getRoot(), title, context.getPackageName())) {
                return true;
            }
        }
        return windowHasDialogTitle(automation.getRootInActiveWindow(), title, context.getPackageName());
    }

    private static boolean windowHasDialogTitle(AccessibilityNodeInfo root, String title, String packageName) {
        if (root == null) {
            return false;
        }
        try {
            CharSequence owner = root.getPackageName();
            if (owner == null || !packageName.contentEquals(owner)) {
                return false;
            }
            List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByText(title);
            if (matches == null) {
                return false;
            }
            boolean found = false;
            for (AccessibilityNodeInfo match : matches) {
                found |= match.isVisibleToUser() && match.getText() != null
                        && title.contentEquals(match.getText());
                match.recycle();
            }
            return found;
        } finally {
            root.recycle();
        }
    }

    private static UiAutomation uiAutomation() {
        return InstrumentationRegistry.getInstrumentation().getUiAutomation();
    }

    private static void await(String description, BooleanSupplier condition, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (true) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            if (condition.getAsBoolean()) {
                return;
            }
            if (SystemClock.uptimeMillis() >= deadline) {
                fail(description);
            }
            SystemClock.sleep(40);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(Object target, String name) {
        try {
            Field field = findField(target.getClass(), name);
            field.setAccessible(true);
            return (T) field.get(target);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void setConsentApi(AiConsentRepository repository, AiConsentApi api) {
        try {
            Field field = findField(AiConsentRepository.class, "api");
            field.setAccessible(true);
            field.set(repository, api);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @SuppressWarnings("unchecked")
    private static BehaviorProcessor<Boolean> processor(Object target, String name) {
        return (BehaviorProcessor<Boolean>) readField(target, name);
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // The field may live on a superclass; keep walking up.
            }
        }
        throw new AssertionError("no field " + name + " on " + type.getName());
    }
}
