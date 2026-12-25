package com.nexachat.core.ui.activity;


import com.nexachat.core.ui.theme.AppPalette;
import com.nexachat.core.ui.policy.BottomNavPolicy;
import com.nexachat.core.ui.policy.DockBadgeRules;
import com.nexachat.core.ui.theme.DockProfile;
import com.nexachat.core.ui.support.InternalLaunchHandoff;
import com.nexachat.core.ui.policy.NotificationNavigationPolicy;
import com.nexachat.core.ui.support.ThemeMapper;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import androidx.activity.EdgeToEdge;
import androidx.core.splashscreen.SplashScreen;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.notification.policy.SocialActivityAlertController;
import com.nexachat.notification.policy.SocialActivityAlertLedger;
import com.nexachat.notification.policy.SocialActivityAlertPolicy;
import com.nexachat.notification.policy.SocialActivityEvents;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.SessionEventsEntryPoint;
import com.nexachat.core.network.client.SettingsRepositoryEntryPoint;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.data.model.ThemeMode;
import com.nexachat.feature.feed.model.ShortVideoLayoutPolicy;
import com.nexachat.feature.groupcall.model.GroupCallWebViewWarmup;
import com.nexachat.feature.profile.viewmodel.AppSettingsViewModel;
import com.nexachat.feature.update.service.AppUpdateCoordinator;
import com.nexachat.feature.update.ui.AppUpdateDialogHost;
import com.nexachat.notification.service.AppUpdateNotifications;
import dagger.hilt.android.AndroidEntryPoint;
import dagger.hilt.android.EntryPointAccessors;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import javax.inject.Inject;

/**
 * Single-activity XML Navigation host for NexaChat.
 */
@AndroidEntryPoint
public class NexaHostActivity extends AppCompatActivity {

    private static final long RECONNECT_BANNER_DELAY_MS = 1500L;
    private static final String STATE_PENDING_OPEN_CONVERSATION_ID = "nexachat.state.PENDING_OPEN_CONVERSATION_ID";
    private static final String STATE_PENDING_OPEN_CLIP_POST_ID = "nexachat.state.PENDING_OPEN_CLIP_POST_ID";
    private static final String STATE_PENDING_ACTIVITY_NOTIFICATION_ID =
            "nexachat.state.PENDING_ACTIVITY_NOTIFICATION_ID";
    private static final String STATE_PENDING_ACTIVITY_KIND = "nexachat.state.PENDING_ACTIVITY_KIND";
    private static final String STATE_PENDING_ACTIVITY_TARGET_ID =
            "nexachat.state.PENDING_ACTIVITY_TARGET_ID";
    private static final String STATE_PENDING_ACTIVITY_ACTOR_ID =
            "nexachat.state.PENDING_ACTIVITY_ACTOR_ID";
    private static final String STATE_PENDING_ACTIVITY_ACTOR_NAME =
            "nexachat.state.PENDING_ACTIVITY_ACTOR_NAME";
    private static final String STATE_PENDING_ACTIVITY_EPOCH =
            "nexachat.state.PENDING_ACTIVITY_EPOCH";

    /** Launch extra carrying a conversation id to open (set by the bubble host). */
    public static final String EXTRA_OPEN_CONVERSATION_ID = "com.nexachat.extra.OPEN_CONVERSATION_ID";
    /** Launch extra carrying a short-video post id to open (set by the bubble host). */
    public static final String EXTRA_OPEN_CLIP_POST_ID = "com.nexachat.extra.OPEN_CLIP_POST_ID";
    /** Launch extra set by a social-activity notification: open the Activity Center. */
    public static final String EXTRA_OPEN_ACTIVITY_CENTER =
            "com.nexachat.extra.OPEN_ACTIVITY_CENTER";
    /** Activity row id (matches the FCM notificationId) to open through the Activity Center. */
    public static final String EXTRA_ACTIVITY_NOTIFICATION_ID =
            "com.nexachat.extra.ACTIVITY_NOTIFICATION_ID";
    public static final String EXTRA_ACTIVITY_KIND = "com.nexachat.extra.ACTIVITY_KIND";
    public static final String EXTRA_ACTIVITY_TARGET_ID = "com.nexachat.extra.ACTIVITY_TARGET_ID";
    public static final String EXTRA_ACTIVITY_ACTOR_ID = "com.nexachat.extra.ACTIVITY_ACTOR_ID";
    public static final String EXTRA_ACTIVITY_ACTOR_NAME = "com.nexachat.extra.ACTIVITY_ACTOR_NAME";
    public static final String EXTRA_ACTIVITY_SESSION_EPOCH =
            "com.nexachat.extra.ACTIVITY_SESSION_EPOCH";

    @Inject com.nexachat.core.network.client.TokenRefresher tokenRefresher;
    @Inject public RealtimeSession realtimeSession;
    @Inject com.nexachat.core.database.dao.ConversationDao conversations;
    @Inject public AppUpdateCoordinator appUpdateCoordinator;
    @Inject public SocialActivityEvents socialActivityEvents;
    @Inject public SocialActivityAlertLedger socialActivityAlertLedger;
    @Inject com.nexachat.feature.groupcall.model.GroupCallEvents groupCallEvents;
    @Inject com.nexachat.feature.groupcall.model.GroupCallAlertLedger groupCallAlertLedger;
    @Inject com.nexachat.notification.policy.ForegroundConversationTracker foregroundConversationTracker;
    @Inject public com.nexachat.call.core.CallManager directCallManager;

    private final CompositeDisposable disposables = new CompositeDisposable();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    @Nullable private AppUpdateDialogHost appUpdateDialogHost;
    private final ActivityResultLauncher<android.content.Intent> unknownSourcesLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    ignored -> {
                        if (appUpdateDialogHost != null) {
                            appUpdateDialogHost.onUnknownSourcesResult();
                        }
                    });
    private boolean pendingLogoutNavigation;
    @Nullable private InternalLaunchHandoff.NotificationTarget pendingNotification;
    @Nullable private String pendingOpenConversationId;
    @Nullable private String pendingOpenClipPostId;
    @Nullable private com.nexachat.feature.activity.model.ActivityNotificationTarget pendingSocialActivity;
    private boolean shortVideoBars;
    private boolean shortVideoEdgeToEdge;
    private boolean previousStatusBarContrastEnforced;
    private boolean previousNavigationBarContrastEnforced;
    private int previousCutoutMode;
    private boolean pendingSessionExpired;
    @Nullable private ThemeMode currentThemeMode;
    private boolean amoledBlackApplied;
    @Nullable private ThemeMode amoledDecisionMode;
    @Nullable private TextView connectivityBanner;
    @Nullable private BottomNavigationView bottomNav;
    @Inject public DockProfile dockProfile;
    @Nullable private SocialActivityAlertController socialActivityAlertController;
    @Nullable private androidx.appcompat.app.AlertDialog socialActivityAlertDialog;
    @Nullable private com.nexachat.feature.groupcall.service.GroupCallAlertController groupCallAlertController;
    @Nullable private androidx.appcompat.app.AlertDialog groupCallAlertDialog;
    @Nullable private String groupCallAlertConversationId;
    private boolean syncingBottomNavSelection;
    @Nullable private ConnectivityManager connectivityManager;
    @Nullable private ConnectivityManager.NetworkCallback networkCallback;
    private boolean networkAvailable = true;
    private boolean socketOpen = true;
    private int currentDestinationId;
    @Nullable private NavController navController;
    private boolean reconnectDelayElapsed;
    private boolean hostFirstFrameDrawn;
    private boolean warmupDrawListenerRegistered;
    private final Runnable showReconnectRunnable = () -> {
        reconnectDelayElapsed = true;
        renderConnectivityBanner();
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            pendingOpenConversationId = savedInstanceState.getString(STATE_PENDING_OPEN_CONVERSATION_ID);
            pendingOpenClipPostId = savedInstanceState.getString(STATE_PENDING_OPEN_CLIP_POST_ID);
            String savedActivityKind = savedInstanceState.getString(STATE_PENDING_ACTIVITY_KIND);
            String savedActivityTargetId =
                    savedInstanceState.getString(STATE_PENDING_ACTIVITY_TARGET_ID);
            String savedActivityActorId =
                    savedInstanceState.getString(STATE_PENDING_ACTIVITY_ACTOR_ID);
            String savedActivityNotificationId =
                    savedInstanceState.getString(STATE_PENDING_ACTIVITY_NOTIFICATION_ID);
            if (savedActivityNotificationId != null || savedActivityKind != null
                    || savedActivityTargetId != null || savedActivityActorId != null) {
                pendingSocialActivity =
                        new com.nexachat.feature.activity.model.ActivityNotificationTarget(
                                savedActivityNotificationId,
                                savedActivityKind,
                                savedActivityTargetId,
                                savedActivityActorId,
                                savedInstanceState.getString(STATE_PENDING_ACTIVITY_ACTOR_NAME),
                                savedInstanceState.getLong(STATE_PENDING_ACTIVITY_EPOCH, -1L));
            }
            if (pendingOpenConversationId != null && savedInstanceState.containsKey("notificationEpoch")) {
                pendingNotification = new InternalLaunchHandoff.NotificationTarget(pendingOpenConversationId,
                        savedInstanceState.getLong("notificationEpoch"),
                        savedInstanceState.getBoolean("notificationReminder"),
                        savedInstanceState.getBoolean("notificationGroup"));
            }
        }
        SettingsRepository settingsRepository =
                EntryPointAccessors.fromApplication(
                                getApplicationContext(), SettingsRepositoryEntryPoint.class)
                        .settingsRepository();
        var appliedColor = settingsRepository.currentAppColor();
        AppPalette.apply(this, appliedColor);
        amoledDecisionMode = settingsRepository.currentThemeMode();
        amoledBlackApplied = ThemeMapper.shouldApplyAmoledBlack(
                settingsRepository.isAmoledBlack(), amoledDecisionMode, isConfigurationNight());
        if (amoledBlackApplied) {
            getTheme().applyStyle(R.style.ThemeOverlay_NexaChat_AmoledBlack, true);
        }
        setContentView(R.layout.activity_nexa_host);
        updateSystemBarAppearance();
        scheduleGroupCallWarmup();

        if (appUpdateCoordinator != null) {
            appUpdateDialogHost = new AppUpdateDialogHost(
                    this, appUpdateCoordinator, unknownSourcesLauncher);
            appUpdateDialogHost.bindBanner(
                    findViewById(R.id.updateBanner),
                    findViewById(R.id.updateBannerText),
                    findViewById(R.id.updateBannerAction),
                    findViewById(R.id.updateBannerLater));
        }

        View hostContainer = findViewById(R.id.hostRoot);
        View insetTarget = hostContainer != null ? hostContainer : findViewById(R.id.nav_host);
        connectivityBanner = findViewById(R.id.connectivityBanner);
        bottomNav = findViewById(R.id.bottomNav);
        if (bottomNav != null) {
            // The root owns system insets. Material must not add them to the pill itself.
            ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (view, insets) -> insets);
            int surface = MaterialColors.getColor(bottomNav, com.google.android.material.R.attr.colorSurfaceContainer);
            bottomNav.setBackgroundTintList(ColorStateList.valueOf(surface));
            insetTarget.addOnLayoutChangeListener((parent, l, t, r, b, ol, ot, or, ob) -> {
                var params = (android.widget.LinearLayout.LayoutParams) bottomNav.getLayoutParams();
                int available = r - l - parent.getPaddingLeft() - parent.getPaddingRight()
                        - params.leftMargin - params.rightMargin;
                int width = Math.min(available, getResources().getDimensionPixelSize(R.dimen.dock_max_width));
                if (width > 0 && params.width != width) {
                    params.width = width;
                    bottomNav.setLayoutParams(params);
                }
            });
            disposables.add(conversations.observeUnreadMessages().distinctUntilChanged()
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(this::renderUnreadBadge, error -> renderUnreadBadge(0)));
        }
        if (insetTarget != null) {
            ViewCompat.setOnApplyWindowInsetsListener(insetTarget, (view, windowInsets) -> {
                if (shortVideoEdgeToEdge) {
                    // The Shorts overlay draws edge to edge and insets its own controls.
                    view.setPadding(0, 0, 0, 0);
                    return windowInsets;
                }
                Insets insets = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars()
                                | WindowInsetsCompat.Type.ime()
                                | WindowInsetsCompat.Type.displayCutout());
                view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            if (getSupportFragmentManager().findFragmentById(R.id.nav_host) instanceof NavHostFragment host) {
                NavController navController = host.getNavController();
                this.navController = navController;
                wireBottomNavigation(navController);
                navController.addOnDestinationChangedListener((controller, destination, args) -> {
                    currentDestinationId = destination.getId();
                    boolean shortVideoImmersive = isShortVideoImmersive(currentDestinationId);
                    updateBottomNavDestination(currentDestinationId,
                            BottomNavPolicy.shouldShowBottomNav(currentDestinationId, shortVideoImmersive));
                    if (currentDestinationId == R.id.shortVideoFragment) {
                        updateShortVideoBars(insetTarget, true);
                    } else if (currentDestinationId == R.id.mediaViewerFragment
                            || currentDestinationId == R.id.cameraCaptureFragment) {
                        applyDarkChromeBars(
                                insetTarget,
                                true,
                                false,
                                currentDestinationId == R.id.mediaViewerFragment
                                        ? R.color.nexa_media_meta_surface
                                        : R.color.nexa_short_video_surface);
                    } else {
                        updateShortVideoBars(insetTarget, false);
                    }
                    renderConnectivityBanner();
                    if (appUpdateDialogHost != null) {
                        appUpdateDialogHost.onDestinationChanged(currentDestinationId);
                    }
                    if (pendingOpenConversationId != null || pendingOpenClipPostId != null
                            || pendingSocialActivity != null) {
                        mainHandler.post(this::dispatchPendingLaunchExtrasIfReady);
                    }
                });
            }
        }
        connectivityManager = getSystemService(ConnectivityManager.class);
        if (realtimeSession != null) {
            disposables.add(realtimeSession.getIsOpen()
                    .subscribeOn(io.reactivex.rxjava3.schedulers.Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(open -> {
                        boolean isOpen = Boolean.TRUE.equals(open);
                        if (isOpen) {
                            socketOpen = true;
                            reconnectDelayElapsed = false;
                            mainHandler.removeCallbacks(showReconnectRunnable);
                        } else if (socketOpen) {
                            socketOpen = false;
                            reconnectDelayElapsed = false;
                            mainHandler.removeCallbacks(showReconnectRunnable);
                            mainHandler.postDelayed(showReconnectRunnable, RECONNECT_BANNER_DELAY_MS);
                        }
                        renderConnectivityBanner();
                    }, ignored -> { }));
        }

        AppSettingsViewModel settings =
                new ViewModelProvider(this).get(AppSettingsViewModel.class);
        settings.getThemeMode().observe(this, this::applyThemeMode);
        settings.getAppColor().observe(this, next -> {
            if (next != null && next != appliedColor && next == settingsRepository.currentAppColor()) recreate();
        });
        settings.getAmoledBlack().observe(this, this::onAmoledBlackChanged);

        SessionEvents sessionEvents =
                EntryPointAccessors.fromApplication(
                                getApplicationContext(), SessionEventsEntryPoint.class)
                        .sessionEvents();
        disposables.add(
                io.reactivex.rxjava3.core.Flowable.merge(
                                sessionEvents.getEvents(), sessionEvents.getLifecycleEvents())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(this::onSessionEvent, ignored -> { }));
        socialActivityAlertController = new SocialActivityAlertController(
                socialActivityEvents.events(),
                tokenRefresher::sessionEpoch,
                tokenRefresher::isSessionCurrent,
                socialActivityAlertLedger,
                new SocialActivityAlertController.Presenter() {
                    @Override
                    public void showAlert(
                            @NonNull ChatEvent.ActivityCreated activity, long sessionEpoch) {
                        showSocialActivityAlert(activity, sessionEpoch);
                    }

                    @Override
                    public void dismissAlert() {
                        dismissSocialActivityAlert();
                    }
                });
        groupCallAlertController = new com.nexachat.feature.groupcall.service.GroupCallAlertController(
                groupCallEvents,
                foregroundConversationTracker,
                groupCallAlertLedger,
                tokenRefresher::isSessionCurrent,
                () -> {
                    var call = directCallManager.currentSessionSnapshot();
                    return call != null
                            && call.getState() != com.nexachat.call.model.CallState.IDLE
                            && call.getState() != com.nexachat.call.model.CallState.ENDED;
                },
                new com.nexachat.feature.groupcall.service.GroupCallAlertController.Presenter() {
                    @Override
                    public void showAlert(
                            @NonNull com.nexachat.feature.groupcall.model.GroupCallEvents.IncomingGroupCall alert) {
                        showGroupCallAlert(alert);
                    }

                    @Override
                    public void dismissAlert(@NonNull String conversationId) {
                        dismissGroupCallAlert(conversationId);
                    }
                });
        handleLaunchExtras(getIntent());
    }

    /**
     * Schedules the one-shot group-call WebView warmup after the host's first
     * frame. Once the process is warm or a timer is pending this is a no-op;
     * after the call screen cancels a pending warmup, resuming the host re-arms it.
     */
    private void scheduleGroupCallWarmup() {
        if (hostFirstFrameDrawn) {
            GroupCallWebViewWarmup.scheduleAfterFirstFrame(getApplicationContext());
            return;
        }
        if (warmupDrawListenerRegistered) return;
        warmupDrawListenerRegistered = true;
        View decor = getWindow().getDecorView();
        decor.getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener() {
            private boolean handled;

            @Override public void onDraw() {
                if (handled) return;
                handled = true;
                hostFirstFrameDrawn = true;
                // API 36 throws when removeOnDrawListener runs inside dispatchOnDraw.
                decor.post(() -> {
                    ViewTreeObserver observer = decor.getViewTreeObserver();
                    if (observer.isAlive()) observer.removeOnDrawListener(this);
                });
                GroupCallWebViewWarmup.scheduleAfterFirstFrame(getApplicationContext());
            }
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        GroupCallWebViewWarmup.noteUserInteraction();
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        GroupCallWebViewWarmup.noteUserInteraction();
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (navController != null && intent.getData() != null) {
            navController.handleDeepLink(intent);
        }
        handleLaunchExtras(intent);
    }

    /**
     * Bubble-mode hosts cannot use the nav graph, so ChatFragment hands the target
     * here: open the requested conversation or clip once the nav host is ready.
     */
    private void handleLaunchExtras(@Nullable Intent intent) {
        if (intent == null) {
            return;
        }
        String clipPostId = intent.getStringExtra(EXTRA_OPEN_CLIP_POST_ID);
        String conversationId = intent.getStringExtra(EXTRA_OPEN_CONVERSATION_ID);
        String nonce = intent.getStringExtra(InternalLaunchHandoff.EXTRA_NONCE);
        boolean openAppUpdate = intent.getBooleanExtra(AppUpdateNotifications.EXTRA_OPEN_APP_UPDATE, false);
        // Strip every navigation extra before any branch so a rejected external intent
        // cannot leave state behind; targets come only from the in-process handoff.
        intent.removeExtra(EXTRA_OPEN_CLIP_POST_ID);
        intent.removeExtra(EXTRA_OPEN_CONVERSATION_ID);
        intent.removeExtra(InternalLaunchHandoff.EXTRA_NONCE);
        intent.removeExtra(AppUpdateNotifications.EXTRA_OPEN_APP_UPDATE);
        intent.removeExtra(EXTRA_OPEN_ACTIVITY_CENTER);
        intent.removeExtra(EXTRA_ACTIVITY_NOTIFICATION_ID);
        intent.removeExtra(EXTRA_ACTIVITY_KIND);
        intent.removeExtra(EXTRA_ACTIVITY_TARGET_ID);
        intent.removeExtra(EXTRA_ACTIVITY_ACTOR_ID);
        intent.removeExtra(EXTRA_ACTIVITY_ACTOR_NAME);
        intent.removeExtra(EXTRA_ACTIVITY_SESSION_EPOCH);
        if (openAppUpdate && appUpdateDialogHost != null) {
            appUpdateDialogHost.openFromNotification();
            return;
        }
        // Activity is exported for launcher/deep links; only an in-app handoff
        // with a matching one-shot nonce may force an Activity Center, conversation or clip open.
        var activity = InternalLaunchHandoff.takeActivity(nonce);
        if (activity != null) {
            pendingNotification = null;
            pendingOpenClipPostId = null;
            pendingOpenConversationId = null;
            pendingSocialActivity =
                    new com.nexachat.feature.activity.model.ActivityNotificationTarget(
                            activity.notificationId(),
                            activity.kind(),
                            activity.targetId(),
                            activity.actorId(),
                            activity.actorName(),
                            activity.sessionEpoch());
            dispatchPendingLaunchExtrasIfReady();
            return;
        }
        var notification = InternalLaunchHandoff.takeNotification(nonce);
        if (notification != null) {
            pendingNotification = notification;
            pendingOpenClipPostId = null;
            pendingOpenConversationId = notification.conversationId();
            dispatchPendingLaunchExtrasIfReady();
            return;
        }
        if (!InternalLaunchHandoff.consume(nonce, conversationId, clipPostId)) {
            return;
        }
        pendingNotification = null;
        if (clipPostId != null && !clipPostId.isBlank()) {
            pendingOpenClipPostId = clipPostId;
            pendingOpenConversationId = null;
        } else if (conversationId != null && !conversationId.isBlank()) {
            pendingOpenConversationId = conversationId;
            pendingOpenClipPostId = null;
        } else {
            return;
        }
        dispatchPendingLaunchExtrasIfReady();
    }

    public boolean hasPendingNotification() {
        return pendingNotification != null;
    }

    private void dispatchPendingLaunchExtrasIfReady() {
        boolean hasChatTarget = (pendingOpenClipPostId != null && !pendingOpenClipPostId.isBlank())
                || (pendingOpenConversationId != null && !pendingOpenConversationId.isBlank());
        if (!hasChatTarget && pendingSocialActivity == null) {
            return;
        }
        NavController nav = navController;
        if (nav == null
                && getSupportFragmentManager().findFragmentById(R.id.nav_host) instanceof NavHostFragment host) {
            nav = host.getNavController();
            navController = nav;
        }
        if (nav == null || getSupportFragmentManager().isStateSaved()) {
            return;
        }
        androidx.navigation.NavDestination destination = nav.getCurrentDestination();
        if (destination == null) {
            return;
        }
        int destId = destination.getId();
        if (destId == R.id.splashFragment) {
            return;
        }
        if (destId == R.id.loginFragment
                || destId == R.id.registerFragment
                || destId == R.id.forgotPasswordFragment
                || destId == R.id.completeProfileFragment) {
            // Private chat launches are cleared when signed out; short clip returns after sign-in.
            pendingOpenConversationId = null;
            pendingNotification = null;
            pendingSocialActivity = null;
            return;
        }
        if (pendingSocialActivity != null) {
            com.nexachat.feature.activity.model.ActivityNotificationTarget social = pendingSocialActivity;
            pendingSocialActivity = null;
            if (!tokenRefresher.isSessionCurrent(social.sessionEpoch())) {
                return;
            }
            try {
                Bundle args = new Bundle();
                putExtraIfPresent(args,
                        com.nexachat.feature.activity.ui.ActivityFragment.ARG_NOTIFICATION_ID,
                        social.notificationId());
                putExtraIfPresent(args,
                        com.nexachat.feature.activity.ui.ActivityFragment.ARG_KIND, social.kind());
                putExtraIfPresent(args,
                        com.nexachat.feature.activity.ui.ActivityFragment.ARG_TARGET_ID,
                        social.targetId());
                putExtraIfPresent(args,
                        com.nexachat.feature.activity.ui.ActivityFragment.ARG_ACTOR_ID,
                        social.actorId());
                putExtraIfPresent(args,
                        com.nexachat.feature.activity.ui.ActivityFragment.ARG_ACTOR_NAME,
                        social.actorName());
                nav.navigate(R.id.activityFragment, args, relaunchOptions(R.id.activityFragment));
            } catch (IllegalArgumentException | IllegalStateException ignored) {
                // Graph not ready; the Activity Center remains reachable from the feed.
            }
            return;
        }
        var notification = pendingNotification;
        pendingNotification = null;
        String clipPostId = pendingOpenClipPostId;
        String conversationId = pendingOpenConversationId;
        pendingOpenClipPostId = null;
        pendingOpenConversationId = null;
        try {
            if (clipPostId != null && !clipPostId.isBlank()) {
                Bundle args = new Bundle();
                args.putString(
                        com.nexachat.feature.feed.model.ShortVideoLinks.ARG_POST_ID, clipPostId);
                nav.navigate(R.id.shortVideoFragment, args, relaunchOptions(R.id.shortVideoFragment));
            } else if (conversationId != null && !conversationId.isBlank()) {
                if (notification != null && !tokenRefresher.isSessionCurrent(notification.epoch())) return;
                boolean board = notification != null && notification.reminder();
                var entry = nav.getCurrentBackStackEntry();
                Bundle current = entry == null ? null : entry.getArguments();
                if (destId == (board ? R.id.groupBoardFragment : R.id.chatFragment)
                        && current != null && conversationId.equals(current.getString("conversationId"))) {
                    return;
                }
                Bundle args = new Bundle();
                args.putString("conversationId", conversationId);
                if (board) {
                    args.putBoolean("isGroup", notification.group());
                    nav.navigate(R.id.groupBoardFragment, args);
                } else {
                    nav.navigate(R.id.chatFragment, args);
                }
            }
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // Graph not ready or destination unreachable; the splash flow lands on inbox.
        }
    }

    /**
     * Nav options for destinations that can be reopened while already on the
     * stack: pop the old copy (inclusive) and launch single-top so repeated
     * notification/alert opens never leave duplicate Activity/Shorts entries.
     */
    @NonNull
    private static NavOptions relaunchOptions(int destinationId) {
        NavOptions.Builder builder = new NavOptions.Builder()
                .setLaunchSingleTop(NotificationNavigationPolicy.singleTop(destinationId));
        int popUpTo = NotificationNavigationPolicy.popUpToInclusive(destinationId);
        if (popUpTo != 0) {
            builder.setPopUpTo(popUpTo, true);
        }
        return builder.build();
    }

    private static void putExtraIfPresent(
            @NonNull Bundle args, @NonNull String key, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            args.putString(key, value.trim());
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        registerConnectivityCallback();
        if (socialActivityAlertController != null) {
            socialActivityAlertController.start();
        }
        if (groupCallAlertController != null) {
            groupCallAlertController.start();
        }
    }

    @Override
    protected void onStop() {
        if (groupCallAlertController != null) {
            groupCallAlertController.stop();
        }
        dismissGroupCallAlert(null);
        if (socialActivityAlertController != null) {
            socialActivityAlertController.stop();
        }
        unregisterConnectivityCallback();
        mainHandler.removeCallbacks(showReconnectRunnable);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (pendingOpenConversationId != null) {
            outState.putString(STATE_PENDING_OPEN_CONVERSATION_ID, pendingOpenConversationId);
            if (pendingNotification != null) {
                outState.putLong("notificationEpoch", pendingNotification.epoch());
                outState.putBoolean("notificationReminder", pendingNotification.reminder());
                outState.putBoolean("notificationGroup", pendingNotification.group());
            }
        }
        if (pendingOpenClipPostId != null) {
            outState.putString(STATE_PENDING_OPEN_CLIP_POST_ID, pendingOpenClipPostId);
        }
        if (pendingSocialActivity != null) {
            if (pendingSocialActivity.notificationId() != null) {
                outState.putString(STATE_PENDING_ACTIVITY_NOTIFICATION_ID,
                        pendingSocialActivity.notificationId());
            }
            if (pendingSocialActivity.kind() != null) {
                outState.putString(STATE_PENDING_ACTIVITY_KIND, pendingSocialActivity.kind());
            }
            if (pendingSocialActivity.targetId() != null) {
                outState.putString(STATE_PENDING_ACTIVITY_TARGET_ID,
                        pendingSocialActivity.targetId());
            }
            if (pendingSocialActivity.actorId() != null) {
                outState.putString(STATE_PENDING_ACTIVITY_ACTOR_ID,
                        pendingSocialActivity.actorId());
            }
            if (pendingSocialActivity.actorName() != null) {
                outState.putString(STATE_PENDING_ACTIVITY_ACTOR_NAME,
                        pendingSocialActivity.actorName());
            }
            outState.putLong(STATE_PENDING_ACTIVITY_EPOCH, pendingSocialActivity.sessionEpoch());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hostFirstFrameDrawn) {
            GroupCallWebViewWarmup.scheduleAfterFirstFrame(getApplicationContext());
        }
        updateSystemBarAppearance();
        if (pendingLogoutNavigation) {
            navigateToLoginIfPossible(pendingSessionExpired);
        } else {
            dispatchPendingLaunchExtrasIfReady();
        }
        refreshNetworkSnapshot();
        renderConnectivityBanner();
        if (appUpdateDialogHost != null) {
            appUpdateDialogHost.checkAndRender(currentDestinationId);
        }
    }

    @Override
    protected void onDestroy() {
        if (groupCallAlertController != null) {
            groupCallAlertController.stop();
            groupCallAlertController = null;
        }
        if (socialActivityAlertController != null) {
            socialActivityAlertController.stop();
            socialActivityAlertController = null;
        }
        dismissGroupCallAlert(null);
        dismissSocialActivityAlert();
        mainHandler.removeCallbacks(showReconnectRunnable);
        if (appUpdateDialogHost != null) {
            appUpdateDialogHost.destroy();
        }
        disposables.clear();
        super.onDestroy();
    }

    /** Foreground in-app friend-request alert shown over whichever screen is active. */
    private void showSocialActivityAlert(
            @NonNull ChatEvent.ActivityCreated activity, long sessionEpoch) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        dismissSocialActivityAlert();
        boolean friendRequest =
                SocialActivityAlertPolicy.KIND_FRIEND_REQUEST.equals(activity.kind());
        String actor = activity.actorName() == null || activity.actorName().isBlank()
                ? getString(R.string.app_name)
                : activity.actorName().trim();
        String title = getString(friendRequest
                ? R.string.social_activity_alert_friend_request_title
                : R.string.social_activity_alert_friend_accepted_title);
        String body = getString(friendRequest
                ? R.string.activity_friend_request
                : R.string.activity_friend_accepted, actor);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(
                this, R.style.ThemeOverlay_NexaChat_MaterialAlertDialog_Emphasized)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton(
                        friendRequest
                                ? R.string.social_activity_alert_view_request
                                : R.string.social_activity_alert_view_friends,
                        (ignored, which) ->
                                openActivityCenterFromInAppAlert(activity, sessionEpoch))
                .setNegativeButton(R.string.action_close, null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            if (socialActivityAlertDialog == dialog) {
                socialActivityAlertDialog = null;
            }
        });
        socialActivityAlertDialog = dialog;
        dialog.show();
    }

    private void dismissSocialActivityAlert() {
        androidx.appcompat.app.AlertDialog dialog = socialActivityAlertDialog;
        socialActivityAlertDialog = null;
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void showGroupCallAlert(
            @NonNull com.nexachat.feature.groupcall.model.GroupCallEvents.IncomingGroupCall alert) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        dismissGroupCallAlert(null);
        String groupName = (alert.groupName() == null || alert.groupName().isBlank())
                ? getString(R.string.group_call_incoming_default_group)
                : alert.groupName().trim();
        String starterName = (alert.starterName() == null || alert.starterName().isBlank())
                ? getString(R.string.group_call_incoming_default_starter)
                : alert.starterName().trim();
        String title = getString(alert.video()
                ? R.string.group_call_incoming_title_video
                : R.string.group_call_incoming_title_audio, groupName);
        String body = getString(alert.video()
                ? R.string.group_call_incoming_body_video
                : R.string.group_call_incoming_body_audio, starterName);
        String convId = alert.conversationId();
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(
                this, R.style.ThemeOverlay_NexaChat_MaterialAlertDialog_Emphasized)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton(
                        alert.video() ? R.string.group_call_join_video : R.string.group_call_join_audio,
                        (ignored, which) -> com.nexachat.feature.groupcall.ui.GroupCallActivity.start(
                                this, convId, alert.video()))
                .setNeutralButton(
                        alert.video() ? R.string.group_call_join_audio : R.string.group_call_join_video,
                        (ignored, which) -> com.nexachat.feature.groupcall.ui.GroupCallActivity.start(
                                this, convId, !alert.video()))
                .setNegativeButton(R.string.group_call_alert_dismiss, null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            if (groupCallAlertDialog == dialog) {
                groupCallAlertDialog = null;
                groupCallAlertConversationId = null;
                if (groupCallAlertController != null) {
                    groupCallAlertController.onAlertDismissed(convId);
                }
            }
        });
        groupCallAlertDialog = dialog;
        groupCallAlertConversationId = convId;
        dialog.show();
    }

    private void dismissGroupCallAlert(@Nullable String conversationId) {
        if (conversationId != null && !conversationId.equals(groupCallAlertConversationId)) {
            return;
        }
        androidx.appcompat.app.AlertDialog dialog = groupCallAlertDialog;
        groupCallAlertDialog = null;
        groupCallAlertConversationId = null;
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void openActivityCenterFromInAppAlert(
            @NonNull ChatEvent.ActivityCreated activity, long sessionEpoch) {
        if (!tokenRefresher.isSessionCurrent(sessionEpoch)) {
            return;
        }
        pendingNotification = null;
        pendingOpenClipPostId = null;
        pendingOpenConversationId = null;
        pendingSocialActivity = new com.nexachat.feature.activity.model.ActivityNotificationTarget(
                trimmedExtra(activity.id()),
                trimmedExtra(activity.kind()),
                trimmedExtra(activity.targetId()),
                trimmedExtra(activity.actorId()),
                trimmedExtra(activity.actorName()),
                sessionEpoch);
        dispatchPendingLaunchExtrasIfReady();
    }

    @Nullable
    private static String trimmedExtra(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
    }

    private void registerConnectivityCallback() {
        refreshNetworkSnapshot();
        renderConnectivityBanner();
        if (connectivityManager == null || networkCallback != null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                mainHandler.post(() -> {
                    networkAvailable = true;
                    renderConnectivityBanner();
                });
            }

            @Override
            public void onLost(@NonNull Network network) {
                mainHandler.post(() -> {
                    refreshNetworkSnapshot();
                    renderConnectivityBanner();
                });
            }
        };
        try {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
            networkCallback = null;
        }
    }

    private void unregisterConnectivityCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (IllegalArgumentException ignored) { }
            networkCallback = null;
        }
    }

    private void refreshNetworkSnapshot() {
        if (connectivityManager == null) {
            networkAvailable = true;
            return;
        }
        try {
            Network active = connectivityManager.getActiveNetwork();
            if (active == null) {
                networkAvailable = false;
                return;
            }
            NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(active);
            networkAvailable = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (SecurityException ignored) {
            networkAvailable = true;
        }
    }

    private void renderConnectivityBanner() {
        TextView banner = connectivityBanner;
        if (banner == null) {
            return;
        }
        boolean suppressedDestination = currentDestinationId == 0
                || currentDestinationId == R.id.splashFragment
                || currentDestinationId == R.id.loginFragment
                || currentDestinationId == R.id.registerFragment
                || currentDestinationId == R.id.forgotPasswordFragment
                || currentDestinationId == R.id.completeProfileFragment
                || currentDestinationId == R.id.shortVideoFragment;
        if (suppressedDestination) {
            banner.setVisibility(View.GONE);
            return;
        }
        if (!networkAvailable) {
            banner.setText(R.string.banner_offline);
            banner.setBackgroundColor(MaterialColors.getColor(
                    banner, com.google.android.material.R.attr.colorErrorContainer));
            banner.setTextColor(MaterialColors.getColor(
                    banner, com.google.android.material.R.attr.colorOnErrorContainer));
            banner.setVisibility(View.VISIBLE);
            return;
        }
        if (!socketOpen && reconnectDelayElapsed) {
            banner.setText(R.string.banner_reconnecting);
            banner.setBackgroundColor(MaterialColors.getColor(
                    banner, com.google.android.material.R.attr.colorSecondaryContainer));
            banner.setTextColor(MaterialColors.getColor(
                    banner, com.google.android.material.R.attr.colorOnSecondaryContainer));
            banner.setVisibility(View.VISIBLE);
            return;
        }
        banner.setVisibility(View.GONE);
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
        AppCompatDelegate.setDefaultNightMode(ThemeMapper.nightMode(mode));
        updateSystemBarAppearance();
    }

    private boolean isShortVideoImmersive(int destinationId) {
        if (destinationId != R.id.shortVideoFragment) {
            return false;
        }
        Configuration config = getResources().getConfiguration();
        // Shorts hides the dock both for the tall portrait overlay and for the landscape
        // player; the overlay-vs-fallback layout decision remains in ShortVideoFragment.
        return com.nexachat.feature.feed.model.ShortVideoLayoutPolicy.hidesDock(
                config.screenWidthDp,
                config.screenHeightDp,
                config.fontScale,
                config.orientation == Configuration.ORIENTATION_LANDSCAPE);
    }

    private void updateShortVideoBars(View host, boolean enabled) {
        Configuration config = getResources().getConfiguration();
        boolean edgeToEdge = enabled && ShortVideoLayoutPolicy.useOverlay(
                config.screenWidthDp,
                config.screenHeightDp,
                config.fontScale,
                config.orientation == Configuration.ORIENTATION_LANDSCAPE);
        applyDarkChromeBars(host, enabled, edgeToEdge, R.color.nexa_short_video_surface);
    }

    @SuppressWarnings("deprecation") // Android 14 and earlier use the window's explicit bar colors.
    private void applyDarkChromeBars(View host, boolean enabled, boolean edgeToEdge, int backgroundColorRes) {
        shortVideoBars = enabled;
        if (shortVideoEdgeToEdge != edgeToEdge) {
            shortVideoEdgeToEdge = edgeToEdge;
            updateShortVideoEdgeToEdge(edgeToEdge);
        }
        int background = getColor(backgroundColorRes);
        // The window paints the current theme (including AMOLED) on every other
        // destination, even when leaving dark chrome for a screen without the dock.
        if (enabled) {
            host.setBackgroundColor(background);
        } else {
            host.setBackground(null);
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            int barColor = enabled && !edgeToEdge ? background : Color.TRANSPARENT;
            getWindow().setStatusBarColor(barColor);
            getWindow().setNavigationBarColor(barColor);
        }
        updateSystemBarAppearance();
        ViewCompat.requestApplyInsets(host);
    }

    private void wireBottomNavigation(@NonNull NavController navController) {
        if (bottomNav == null) {
            return;
        }
        bottomNav.setOnItemSelectedListener(item -> {
            if (syncingBottomNavSelection) {
                return true;
            }
            int itemId = item.getItemId();
            if (navController.getCurrentDestination() != null
                    && navController.getCurrentDestination().getId() == itemId) {
                return true;
            }
            try {
                navController.navigate(itemId, null, BottomNavPolicy.buildTabSwitchNavOptions());
                return true;
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        });
    }

    private void renderUnreadBadge(int count) {
        if (bottomNav == null) return;
        if (count <= 0) {
            bottomNav.removeBadge(R.id.inboxFragment);
            updateUnreadBadgeAccessibility(0);
            return;
        }
        com.google.android.material.badge.BadgeDrawable badge = bottomNav.getOrCreateBadge(R.id.inboxFragment);
        badge.setBackgroundColor(MaterialColors.getColor(bottomNav, com.google.android.material.R.attr.colorTertiary));
        badge.setBadgeTextColor(MaterialColors.getColor(bottomNav, com.google.android.material.R.attr.colorOnTertiary));
        badge.setHorizontalOffset(-getResources().getDimensionPixelSize(R.dimen.space_xs));
        badge.setMaxNumber(99);
        badge.setContentDescriptionQuantityStringsResource(R.plurals.inbox_unread_messages);
        badge.setNumber(count);
        updateUnreadBadgeAccessibility(count);
    }

    @Nullable
    private String unreadBadgeLabel(int count) {
        if (count <= 0) {
            return null;
        }
        return getResources().getQuantityString(R.plurals.inbox_unread_messages, count, count);
    }

    /**
     * Material's NavigationBarItemView exposes only the tab title to TalkBack; the badge
     * drawable is painted over the icon and ignored by accessibility services. Mirror the
     * unread count into the Chats tab item's own content/state description so TalkBack reads
     * "Chats, 3 unread messages" and hears the updated count on change.
     */
    private void updateUnreadBadgeAccessibility(int count) {
        if (bottomNav == null) return;
        View chatsItem = bottomNav.findViewById(R.id.inboxFragment);
        if (chatsItem == null) return;
        String title = getString(R.string.nav_tab_chats);
        String unreadLabel = unreadBadgeLabel(count);
        String description = DockBadgeRules.contentDescription(title, unreadLabel);
        String state = DockBadgeRules.stateDescription(count, unreadLabel);
        if (!description.contentEquals(
                chatsItem.getContentDescription() == null ? "" : chatsItem.getContentDescription())) {
            chatsItem.setContentDescription(description);
        }
        CharSequence currentState = androidx.core.view.ViewCompat.getStateDescription(chatsItem);
        if (!java.util.Objects.equals(state, currentState == null ? null : currentState.toString())) {
            ViewCompat.setStateDescription(chatsItem, state);
        }
    }

    /**
     * Switches to a top-level tab through the dock so its checked state and
     * saved back stack stay in sync with deep links from screens inside a tab.
     */
    public boolean selectBottomNavDestination(@androidx.annotation.IdRes int destinationId) {
        if (bottomNav == null || bottomNav.getMenu().findItem(destinationId) == null) {
            return false;
        }
        if (bottomNav.getSelectedItemId() == destinationId) {
            if (navController != null
                    && (navController.getCurrentDestination() == null
                    || navController.getCurrentDestination().getId() != destinationId)) {
                try {
                    navController.navigate(
                            destinationId, null, BottomNavPolicy.buildTabSwitchNavOptions());
                } catch (IllegalArgumentException ignored) {
                    return false;
                }
            }
            return true;
        }
        bottomNav.setSelectedItemId(destinationId);
        return true;
    }

    private void updateBottomNavDestination(int destinationId, boolean visible) {
        if (bottomNav == null) {
            return;
        }
        bottomNav.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            return;
        }
        dockProfile.attach(this, bottomNav, disposables);
        MenuItem item = bottomNav.getMenu().findItem(destinationId);
        if (item != null && bottomNav.getSelectedItemId() != destinationId) {
            syncingBottomNavSelection = true;
            bottomNav.setSelectedItemId(destinationId);
            syncingBottomNavSelection = false;
        }
    }

    @SuppressWarnings("deprecation") // The overlay draws its own contrast behind the system bars.
    private void updateShortVideoEdgeToEdge(boolean enabled) {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams attributes = window.getAttributes();
                if (enabled) {
                    previousCutoutMode = attributes.layoutInDisplayCutoutMode;
                    attributes.layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                } else {
                    attributes.layoutInDisplayCutoutMode = previousCutoutMode;
                }
                window.setAttributes(attributes);
            }
        }
        View insetTarget = findViewById(R.id.hostRoot);
        if (insetTarget != null) {
            ViewCompat.requestApplyInsets(insetTarget);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (enabled) {
                previousStatusBarContrastEnforced = window.isStatusBarContrastEnforced();
                previousNavigationBarContrastEnforced = window.isNavigationBarContrastEnforced();
            }
            window.setStatusBarContrastEnforced(!enabled && previousStatusBarContrastEnforced);
            window.setNavigationBarContrastEnforced(!enabled && previousNavigationBarContrastEnforced);
        }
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
        if (event instanceof SessionEvents.Event.SessionClosing
                || event instanceof SessionEvents.Event.SessionAvailable) {
            pendingSocialActivity = null;
            dismissSocialActivityAlert();
            return;
        }
        boolean sessionExpired = event instanceof SessionEvents.Event.ReauthenticationRequired;
        if (!(event instanceof SessionEvents.Event.LoggedOut) && !sessionExpired) {
            return;
        }
        pendingOpenConversationId = null;
        pendingNotification = null;
        pendingSocialActivity = null;
        dismissSocialActivityAlert();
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
            } else if (current != null && current.getDestination().getId() == R.id.searchFragment
                    && current.getArguments() != null) {
                String rawQr = current.getArguments().getString("qrUserId");
                if (rawQr == null) {
                    rawQr = current.getArguments().getString(
                            com.nexachat.feature.auth.service.AuthNav.ARG_RETURN_QR_USER_ID);
                }
                String safeQr = com.nexachat.feature.auth.service.AuthNav.validatedQrUserId(rawQr);
                if (safeQr != null) {
                    loginArgs = new Bundle();
                    loginArgs.putString(
                            com.nexachat.feature.auth.service.AuthNav.ARG_RETURN_QR_USER_ID, safeQr);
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
                            instanceof com.nexachat.feature.feed.ui.ShortVideoFragment shortVideo
                                    ? shortVideo.currentPostId()
                                    : null;
                    if (returnPostId == null && current.getArguments() != null) {
                        returnPostId = current.getArguments().getString(
                                com.nexachat.feature.feed.model.ShortVideoLinks.ARG_POST_ID);
                    }
                    if (returnPostId != null) {
                        loginArgs.putString(
                                com.nexachat.feature.feed.model.ShortVideoLinks.ARG_RETURN_POST_ID,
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
