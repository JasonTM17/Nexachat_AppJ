package com.nexachat.core.common;

import android.app.Activity;
import android.app.LocaleManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Locale;

/**
 * Per-app language apply/persist without AppCompat (absent from the dependency
 * graph, so {@code AppCompatDelegate.setApplicationLocales} is unavailable).
 *
 * <p>API 33+ uses {@link LocaleManager#setApplicationLocales}. Below that, the
 * tag lives in SharedPreferences and {@link #wrapContext} merges it at
 * {@code attachBaseContext}. SharedPreferences rather than DataStore because
 * attachBaseContext is synchronous.
 */
public final class AppLocaleManager {
    private static final String PREFS = "nexachat_locale";
    private static final String KEY_TAG = "language_tag";

    /**
     * Set only by JVM tests. Production leaves this null and reads real preferences.
     * Tests clear it when they finish.
     */
    @Nullable static SharedPreferences preferencesForTest;

    /**
     * JVM tests set this so {@code apply(SYSTEM)} does not touch a stub {@code Context}.
     * Production leaves it false.
     */
    static boolean useEmptySystemLocalesForTest;

    private AppLocaleManager() {
    }

    /** The active selection — framework value on 33+, stored pref below. */
    public static LanguageOption current(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            LocaleManager localeManager = context.getSystemService(LocaleManager.class);
            String tags = localeManager == null
                    ? null
                    : localeManager.getApplicationLocales().toLanguageTags();
            return LanguageOption.fromTag(tags);
        }
        return LanguageOption.fromTag(prefs(context).getString(KEY_TAG, null));
    }

    /**
     * Locale active for {@code context}'s resources: the per-app locale on API 33+
     * or the wrapped locale below 33, falling back to {@link Locale#getDefault()}
     * when the configuration has no locale. {@code Locale.getDefault()} alone is not
     * reliable after a cold start because only an explicit change mirrors it.
     */
    @NonNull
    public static Locale contextLocale(@Nullable Context context) {
        Resources resources = context == null ? null : context.getResources();
        Configuration config = resources == null ? null : resources.getConfiguration();
        LocaleList locales = config == null ? null : config.getLocales();
        return locales != null && !locales.isEmpty() ? locales.get(0) : Locale.getDefault();
    }

    /**
     * Applies {@code option} immediately and makes it survive restarts. On 33+
     * the platform persists and reconfigures activities; below that the tag is
     * stored and the current activity is recreated so {@link #wrapContext}
     * rebuilds it in the new locale. Both paths also align
     * {@link Locale#getDefault()} so java.util formatters (relative
     * timestamps) follow the choice.
     */
    public static void apply(Context context, LanguageOption option) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            LocaleManager localeManager = context.getSystemService(LocaleManager.class);
            if (localeManager != null) {
                localeManager.setApplicationLocales(localeList(option));
            }
            // The platform reconfigures activities on 33+, but java.util
            // formatters still consult Locale.getDefault(): mirror the <33
            // default-locale update so relative timestamps follow the choice.
            Locale target = defaultLocaleFor(option, context);
            if (target != null) {
                Locale.setDefault(target);
            }
            return;
        }
        prefs(context).edit().putString(KEY_TAG, option.getTag()).apply();
        // java.util formatters consult Locale.getDefault(), not the activity configuration.
        Locale target = defaultLocaleFor(option, context);
        if (target != null) {
            Locale.setDefault(target);
        }
        Activity activity = findActivity(context);
        if (activity != null) {
            activity.recreate();
        }
    }

    /**
     * The locale java.util formatters should adopt for {@code option}: the
     * chosen language, or the first system locale when following the system.
     * Null (system with no readable locales) leaves {@link Locale#getDefault()}
     * untouched.
     */
    @Nullable
    static Locale defaultLocaleFor(LanguageOption option, Context context) {
        if (option == LanguageOption.SYSTEM) {
            LocaleList locales = systemLocales(context);
            return locales == null || locales.isEmpty() ? null : locales.get(0);
        }
        return locale(option);
    }

    /**
     * {@code attachBaseContext} hook for API &lt;33. Returns {@code base} untouched
     * on 33+ and when SYSTEM is selected.
     */
    // All locales ship together (bundle.language.enableSplit = false, pinned by PlayTargetSdkContractTest).
    @android.annotation.SuppressLint("AppBundleLocaleChanges")
    public static Context wrapContext(Context base) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return base;
        }
        LanguageOption option = LanguageOption.fromTag(prefs(base).getString(KEY_TAG, null));
        if (option == LanguageOption.SYSTEM) {
            return base;
        }
        Locale.setDefault(locale(option));
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocales(localeList(option));
        return base.createConfigurationContext(config);
    }

    private static SharedPreferences prefs(Context context) {
        if (preferencesForTest != null) {
            return preferencesForTest;
        }
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Nullable
    private static LocaleList systemLocales(Context context) {
        if (useEmptySystemLocalesForTest) {
            return null;
        }
        Resources systemResources = Resources.getSystem();
        if (systemResources == null) {
            return null;
        }
        Configuration config = systemResources.getConfiguration();
        return config == null ? null : config.getLocales();
    }

    private static Locale locale(LanguageOption option) {
        return Locale.forLanguageTag(option.getTag());
    }

    private static LocaleList localeList(LanguageOption option) {
        if (option.getTag().isEmpty()) {
            return LocaleList.getEmptyLocaleList();
        }
        return LocaleList.forLanguageTags(option.getTag());
    }

    /** Walks ContextWrapper layers to the Activity; null for app contexts. */
    @Nullable
    private static Activity findActivity(@Nullable Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity activity) {
                return activity;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }
}
