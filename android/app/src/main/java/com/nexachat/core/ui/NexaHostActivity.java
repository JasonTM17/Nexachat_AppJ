package com.nexachat.core.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.network.SessionEvents;
import com.nexachat.core.network.SessionEventsEntryPoint;
import com.nexachat.core.network.SettingsRepositoryEntryPoint;
import com.nexachat.data.SettingsRepository;
import com.nexachat.data.ThemeMode;
import com.nexachat.feature.profile.AppSettingsViewModel;
import dagger.hilt.android.AndroidEntryPoint;
import dagger.hilt.android.EntryPointAccessors;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;

/**
 * Single-activity XML Navigation host for NexaChat.
 */
@AndroidEntryPoint
public class NexaHostActivity extends AppCompatActivity {

    private final CompositeDisposable disposables = new CompositeDisposable();
    private boolean pendingLogoutNavigation;
    private boolean shortVideoBars;
    private boolean pendingSessionExpired;
    @Nullable private ThemeMode currentThemeMode;
    private boolean amoledBlackApplied;
    @Nullable private ThemeMode amoledDecisionMode;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SettingsRepository settingsRepository =
                EntryPointAccessors.fromApplication(
                                getApplicationContext(), SettingsRepositoryEntryPoint.class)
                        .settingsRepository();
        amoledDecisionMode = settingsRepository.getThemeMode().blockingFirst();
        amoledBlackApplied = ThemeMapper.shouldApplyAmoledBlack(
                settingsRepository.isAmoledBlack(), amoledDecisionMode, isConfigurationNight());
        if (amoledBlackApplied) {
            getTheme().applyStyle(R.style.ThemeOverlay_NexaChat_AmoledBlack, true);
        }
        setContentView(R.layout.activity_nexa_host);
        updateSystemBarAppearance();

        View navHost = findViewById(R.id.nav_host);
        if (navHost != null) {
            ViewCompat.setOnApplyWindowInsetsListener(navHost, (view, windowInsets) -> {
                Insets insets = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
                view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            if (getSupportFragmentManager().findFragmentById(R.id.nav_host) instanceof NavHostFragment host) {
                host.getNavController().addOnDestinationChangedListener((controller, destination, args) ->
                        updateShortVideoBars(navHost, destination.getId() == R.id.shortVideoFragment));
            }
        }

        AppSettingsViewModel settings =
                new ViewModelProvider(this).get(AppSettingsViewModel.class);
        settings.getThemeMode().observe(this, this::applyThemeMode);
        settings.getAmoledBlack().observe(this, this::onAmoledBlackChanged);

        SessionEvents sessionEvents =
                EntryPointAccessors.fromApplication(
                                getApplicationContext(), SessionEventsEntryPoint.class)
                        .sessionEvents();
        disposables.add(
                sessionEvents.getEvents()
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(this::onSessionEvent, ignored -> { }));
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateSystemBarAppearance();
        if (pendingLogoutNavigation) {
            navigateToLoginIfPossible(pendingSessionExpired);
        }
    }

    @Override
    protected void onDestroy() {
        disposables.clear();
        super.onDestroy();
    }

    /**
     * The observer resolves against the same stored mode the pre-inflation
     * decision used until the theme LiveData delivers its first value, so an
     * unchanged preference can never trigger a recreate loop.
     */
    private void onAmoledBlackChanged(boolean enabled) {
        ThemeMode mode = currentThemeMode != null ? currentThemeMode : amoledDecisionMode;
        boolean effective =
                ThemeMapper.shouldApplyAmoledBlack(enabled, mode, isConfigurationNight());
        if (effective != amoledBlackApplied) {
            amoledBlackApplied = effective;
            recreate();
        }
    }

    private boolean isConfigurationNight() {
        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightMode == Configuration.UI_MODE_NIGHT_YES;
    }

    private void applyThemeMode(@Nullable ThemeMode mode) {
        currentThemeMode = mode;
        int nightMode;
        if (mode == null || mode == ThemeMode.SYSTEM) {
            nightMode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        } else if (mode == ThemeMode.LIGHT) {
            nightMode = AppCompatDelegate.MODE_NIGHT_NO;
        } else {
            nightMode = AppCompatDelegate.MODE_NIGHT_YES;
        }
        AppCompatDelegate.setDefaultNightMode(nightMode);
        updateSystemBarAppearance();
    }

    @SuppressWarnings("deprecation") // Android 14 and earlier use the window's explicit bar colors.
    private void updateShortVideoBars(View host, boolean enabled) {
        if (shortVideoBars == enabled) return;
        shortVideoBars = enabled;
        int background = getColor(R.color.nexa_short_video_surface);
        if (enabled) host.setBackgroundColor(background);
        else host.setBackground(null);
        if (Build.VERSION.SDK_INT < 35) {
            getWindow().setStatusBarColor(enabled ? background : Color.TRANSPARENT);
            getWindow().setNavigationBarColor(enabled ? background : Color.TRANSPARENT);
        }
        updateSystemBarAppearance();
    }

    private void updateSystemBarAppearance() {
        boolean isDark;
        if (currentThemeMode == ThemeMode.DARK) {
            isDark = true;
        } else if (currentThemeMode == ThemeMode.LIGHT) {
            isDark = false;
        } else {
            int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            isDark = (nightMode == Configuration.UI_MODE_NIGHT_YES);
        }
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!isDark && !shortVideoBars);
            controller.setAppearanceLightNavigationBars(!isDark && !shortVideoBars);
        }
    }

    private void onSessionEvent(@NonNull SessionEvents.Event event) {
        boolean sessionExpired = event instanceof SessionEvents.Event.ReauthenticationRequired;
        if (!(event instanceof SessionEvents.Event.LoggedOut) && !sessionExpired) {
            return;
        }
        if (getSupportFragmentManager().isStateSaved()) {
            deferLoginNavigation(sessionExpired);
            return;
        }
        navigateToLoginIfPossible(sessionExpired);
    }

    private void navigateToLoginIfPossible(boolean sessionExpired) {
        boolean showSessionExpired = sessionExpired || pendingSessionExpired;
        if (getSupportFragmentManager().isStateSaved()) {
            deferLoginNavigation(showSessionExpired);
            return;
        }
        NavHostFragment host =
                (NavHostFragment)
                        getSupportFragmentManager().findFragmentById(R.id.nav_host);
        if (host == null) {
            deferLoginNavigation(showSessionExpired);
            return;
        }
        NavController nav = host.getNavController();
        try {
            Bundle loginArgs = null;
            androidx.navigation.NavBackStackEntry current = nav.getCurrentBackStackEntry();
            if (current != null && current.getDestination().getId() == R.id.inviteJoinFragment) {
                String token = current.getArguments() == null
                        ? null : current.getArguments().getString("token");
                if (token != null) {
                    loginArgs = new Bundle();
                    loginArgs.putString("returnInviteToken", token);
                }
            }
            if (showSessionExpired) {
                if (loginArgs == null) {
                    loginArgs = new Bundle();
                }
                if (current != null && current.getDestination().getId() == R.id.shortVideoFragment) {
                    androidx.fragment.app.Fragment activeFragment =
                            host.getChildFragmentManager().getPrimaryNavigationFragment();
                    String returnPostId = activeFragment
                            instanceof com.nexachat.feature.feed.ShortVideoFragment shortVideo
                                    ? shortVideo.currentPostId()
                                    : null;
                    if (returnPostId == null && current.getArguments() != null) {
                        returnPostId = current.getArguments().getString(
                                com.nexachat.feature.feed.ShortVideoLinks.ARG_POST_ID);
                    }
                    if (returnPostId != null) {
                        loginArgs.putString(
                                com.nexachat.feature.feed.ShortVideoLinks.ARG_RETURN_POST_ID,
                                returnPostId);
                    }
                }
                loginArgs.putBoolean("showSessionExpired", true);
            }
            nav.navigate(R.id.action_global_login, loginArgs);
            pendingLogoutNavigation = false;
            pendingSessionExpired = false;
        } catch (IllegalStateException ignored) {
            deferLoginNavigation(showSessionExpired);
        }
    }

    private void deferLoginNavigation(boolean sessionExpired) {
        pendingLogoutNavigation = true;
        pendingSessionExpired = pendingSessionExpired || sessionExpired;
    }
}
