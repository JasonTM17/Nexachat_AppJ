package com.nexachat.feature;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Regression contract guards for Phase 4 (wt-p04) defects A-H7, A-H8, A-H9, A-H10,
 * A-H11, A-H12, A-M1, A-M2, A-M4, A-M5, A-M6, A-M7, A-M8. Each assertion fails on the
 * pre-fix source and passes on the fixed source.
 */
public final class Pass3Phase04RegressionContractTest {

    @Test
    public void notificationLaunchPreservesTaskAndAdmission() throws Exception {
        String open = read("com/nexachat/notification/ui/NotificationOpenActivity.java");
        String social = read("com/nexachat/notification/service/SocialActivityNotifications.java");
        assertFalse(open.contains("createTaskStackBuilder"));
        assertTrue(open.contains("admission.syncAndCheck") && open.contains("admission.runIfCurrent"));
        assertTrue(open.contains("FLAG_ACTIVITY_SINGLE_TOP"));
        assertTrue(social.contains("FLAG_ACTIVITY_SINGLE_TOP"));
    }

    // ---------------------------------------------------------------- A-H7

    @Test
    public void chatFragmentBubbleModeNeverCallsFindNavController() throws Exception {
        String chat = read("com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue("ChatFragment must track bubbleMode from arguments",
                chat.contains("private boolean bubbleMode;")
                        && chat.contains("getBoolean(ARG_BUBBLE_MODE, false)"));
        assertTrue("ChatFragment must expose a non-throwing nav lookup",
                chat.contains("safeNavController()")
                        && chat.contains("catch (IllegalStateException noNavHost)"));
        assertTrue("onPickCamera must branch on bubbleMode",
                chat.contains("if (bubbleMode) {")
                        && chat.contains("openInFullApp(null);"));
        assertTrue("onMessageTap deep-linked clip must branch on bubbleMode",
                chat.contains("openInFullApp(clip);"));
        assertFalse("onPickCamera must not call findNavController directly anymore",
                chat.contains("findNavController(this).navigate(R.id.cameraCaptureFragment"));
        assertFalse("onMessageTap must not call findNavController directly anymore",
                chat.contains("findNavController(this).navigate(R.id.shortVideoFragment"));
    }

    @Test
    public void nexaHostActivityConsumesBubbleLaunchExtras() throws Exception {
        String host = read("com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue("NexaHostActivity must declare the open-conversation extra",
                host.contains("EXTRA_OPEN_CONVERSATION_ID"));
        assertTrue("NexaHostActivity must declare the open-clip extra",
                host.contains("EXTRA_OPEN_CLIP_POST_ID"));
        assertTrue("NexaHostActivity must handle launch extras",
                host.contains("handleLaunchExtras(getIntent())")
                        && host.contains("onNewIntent("));
        assertTrue("Extras must navigate to chat or short video",
                host.contains("nav.navigate(R.id.chatFragment, args)")
                        && host.contains("nav.navigate(R.id.shortVideoFragment, args, relaunchOptions(R.id.shortVideoFragment))"));
        assertTrue("Launch extras must require the in-app handoff nonce",
                host.contains("InternalLaunchHandoff.consume(nonce, conversationId, clipPostId)"));
    }

    @Test
    public void qrSheetConfirmsExternalDeepLinkBeforeAddingAContact() throws Exception {
        String qr = read("com/nexachat/feature/contacts/ui/QrFriendSheetFragment.java");
        assertTrue("pre-scanned deep links must ask for confirmation first",
                qr.contains("confirmExternalScan(preScanned)")
                        && qr.contains("MaterialAlertDialogBuilder"));
        assertTrue("confirmation must guard the contact mutation",
                qr.contains("setPositiveButton(R.string.qr_confirm_add_button")
                        && qr.contains("handleDecodedPayload(payload)"));
    }

    // ---------------------------------------------------------------- A-H8

    @Test
    public void manifestUserDeepLinkRequiresTrailingSlashSegment() throws Exception {
        String manifest = readManifest();
        assertTrue("https user filter must use pathPrefix=\"/user/\"",
                manifest.contains("android:pathPrefix=\"/user/\""));
        assertFalse("overbroad pathPrefix=\"/user\" must be gone",
                manifest.contains("android:pathPrefix=\"/user\""));
    }

    @Test
    public void userSearchGatesQrDeepLinkBehindSession() throws Exception {
        String src = read("com/nexachat/feature/contacts/ui/UserSearchFragment.java");
        assertTrue("UserSearchFragment must inject TokenStore",
                src.contains("@Inject public TokenStore tokenStore;")
                        || src.contains("@Inject TokenStore tokenStore;"));
        assertTrue("qrUserId handling must verify a valid refresh credential first",
                src.contains("openScannedUserSheetIfAuthenticated(qrUserId)")
                        && src.contains("getHasValidRefresh().first(false)"));
        assertTrue("signed-out deep link must redirect to login with returnQrUserId",
                src.contains("if (!Boolean.TRUE.equals(hasSession))")
                        && src.contains("ARG_RETURN_QR_USER_ID")
                        && src.contains("R.id.action_global_login"));
    }

    // ---------------------------------------------------------------- A-H9

    @Test
    public void appUpdateDialogHostTracksLatestDestinationAndCleansUp() throws Exception {
        String src = read("com/nexachat/feature/update/ui/AppUpdateDialogHost.java");
        assertTrue("host must store latestDestinationId",
                src.contains("private int latestDestinationId;"));
        assertTrue("async checkForUpdate callback must read latestDestinationId",
                src.contains("renderDecision(decision, this.latestDestinationId)"));
        assertTrue("onDestinationChanged must update latestDestinationId",
                src.contains("this.latestDestinationId = currentDestinationId;"));
        assertTrue("destroy() must drop handler callbacks",
                src.contains("mainHandler.removeCallbacksAndMessages(null);"));
        assertTrue("destroy() must dispose the active download",
                src.contains("activeDownload.dispose()")
                        && src.contains("activeDownload = null;")
                        && src.contains("pendingPermissionMetadata = null;")
                        && src.contains("downloadInFlight = false;"));
        assertTrue("progress callbacks must guard against a dead activity",
                src.contains("if (activity.isFinishing() || activity.isDestroyed())"));
    }

    // ---------------------------------------------------------------- A-H10

    @Test
    public void shortVideoDeepLinkKeepsPagingAfterFirstClip() throws Exception {
        String src = read("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue("validateSelected must kick off background paging after showClip",
                src.contains("showClip(post);")
                        && src.contains("if (history.canLoadMore && !loading) {")
                        && src.contains("loadPage();"));
        assertTrue("loadPage must not run concurrently or when exhausted",
                src.contains("if (binding == null || loading || !history.canLoadMore) return;"));
    }

    @Test
    public void fitImmersiveVideoDelegatesToActivePagerPage() throws Exception {
        String fragment = read("com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue("fragment must delegate resizing to the pager adapter",
                fragment.contains("pagerAdapter.fitActiveVideo();"));
        assertFalse("fragment must no longer read the unbound clipPlayer",
                fragment.contains("binding.clipPlayer.getPlayer()"));

        String adapter = read("com/nexachat/feature/feed/adapter/ShortVideoPagerAdapter.java");
        assertTrue("adapter must expose fitActiveVideo on the active holder's PlayerView",
                adapter.contains("void fitActiveVideo()")
                        && adapter.contains("holder.playerView.getPlayer()")
                        && adapter.contains("holder.playerView.setResizeMode("));
        assertTrue("adapter must refit on video size changes",
                adapter.contains("onVideoSizeChanged")
                        && adapter.contains("addListener(videoSizeListener)"));
        assertTrue("adapter must know immersive mode and clear it on recycle",
                adapter.contains("setImmersiveMode(boolean")
                        && adapter.contains("removeListener(videoSizeListener)"));
    }

    // ---------------------------------------------------------------- A-H11

    @Test
    public void cameraCaptureGuardsDeliverResultAndSingleLensDevices() throws Exception {
        String src = read("com/nexachat/feature/camera/ui/CameraCaptureFragment.java");
        assertTrue("deliverResult must bail out when state is saved",
                src.contains("if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved())"));
        assertTrue("navigateUp must be safe without a nav host",
                src.contains("catch (IllegalStateException noNavHost)"));
        assertTrue("both lenses must be probed before binding",
                src.contains("hasLens(CameraSelector.DEFAULT_BACK_CAMERA)")
                        && src.contains("hasLens(CameraSelector.DEFAULT_FRONT_CAMERA)")
                        && src.contains("provider.hasCamera(selector)"));
        assertTrue("lens toggle must hide on single-camera devices",
                src.contains("cameraSwitchLens.setVisibility(twoLenses ? View.VISIBLE : View.GONE)"));
        assertTrue("lensFacing must fall back to the available lens",
                src.contains("lensFacing = CameraSelector.LENS_FACING_BACK;")
                        && src.contains("lensFacing = CameraSelector.LENS_FACING_FRONT;"));
    }

    // ---------------------------------------------------------------- A-H12

    @Test
    public void qrFriendSheetGuardsCameraCallbacksAndNavigation() throws Exception {
        String src = read("com/nexachat/feature/contacts/ui/QrFriendSheetFragment.java");
        assertTrue("camera callbacks must be generation-checked",
                src.contains("private volatile int cameraGeneration;")
                        && src.contains("final int generation = ++cameraGeneration;")
                        && src.contains("generation != cameraGeneration"));
        assertTrue("preview surface must be tracked and released",
                src.contains("@Nullable private Surface previewSurface;")
                        && src.contains("releasePreviewSurface();"));
        assertTrue("stopCamera must join the camera thread",
                src.contains("thread.quitSafely();")
                        && src.contains("thread.join(250L);"));
        int navIdx = src.indexOf("NavHostFragment.findNavController(this);");
        int dismissIdx = src.indexOf("dismissAllowingStateLoss();", navIdx < 0 ? 0 : navIdx);
        assertTrue("openFriendChat must resolve the NavController before dismissing",
                navIdx >= 0 && dismissIdx > navIdx);
        assertTrue("openFriendChat must verify fragment state before navigating",
                src.contains("if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved())"));
        assertTrue("openFriendChat must verify a current destination",
                src.contains("if (nav.getCurrentDestination() == null)"));
    }

    // ---------------------------------------------------------------- A-M1

    @Test
    public void groupDetailInitializesViewModelBeforePicker() throws Exception {
        String src = read("com/nexachat/feature/group/ui/GroupDetailFragment.java");
        int onCreateIdx = src.indexOf("public void onCreate(");
        int vmIdx = src.indexOf("viewModel = new ViewModelProvider(this).get(GroupDetailViewModel.class);", onCreateIdx);
        int registerIdx = src.indexOf("registerForActivityResult(", onCreateIdx);
        assertTrue("viewModel must be created in onCreate before the picker registration",
                onCreateIdx >= 0 && vmIdx > onCreateIdx && registerIdx > vmIdx);
        assertTrue("picker callback must null-check viewModel",
                src.contains("if (uri != null && viewModel != null) {"));
        assertTrue("avatar click must null-check avatarPicker",
                src.contains("if (avatarPicker != null) {"));
    }

    // ---------------------------------------------------------------- A-M2

    @Test
    public void groupBoardReaddsTabsOnlyWhenRemindersTabIsMissing() throws Exception {
        String src = read("com/nexachat/feature/groupboard/GroupBoardFragment.java");
        assertTrue("addTabs must be guarded on the retained child fragment",
                src.contains("if (getChildFragmentManager().findFragmentByTag(TAG_REMINDERS) == null) {")
                        && src.contains("addTabs();"));
        assertFalse("savedInstanceState-only guard must be gone",
                src.contains("if (savedInstanceState == null) {\n            addTabs();"));
    }

    // ---------------------------------------------------------------- A-M4

    @Test
    public void liveLocationShareIsScopedToThisConversation() throws Exception {
        String chat = read("com/nexachat/feature/chat/ui/ChatFragment.java");
        assertTrue(chat.contains("location.onShareLiveLocationRequested(latitude, longitude, durationSeconds)"));
        assertTrue(chat.contains("liveLocationSender, liveLocationTracker, conversationId, () -> state"));
        String src = read("com/nexachat/feature/chat/service/ChatLocationController.java");
        assertTrue("must reject when another conversation is already sharing",
                src.contains("active.isSharing() && !conversationId.equals(active.conversationId())"));
        assertTrue("shares observer must filter strictly on conversationId",
                src.contains("if (!conversationId.equals(share.conversationId())) {")
                        && src.contains("return;"));
        int filterIdx = src.indexOf("if (!conversationId.equals(share.conversationId())) {");
        int serviceIdx = src.indexOf("LiveLocationShareService", filterIdx);
        int startedIdx = src.indexOf("R.string.live_location_started", filterIdx);
        assertTrue("service start and started snackbar must come after the filter",
                serviceIdx > filterIdx && startedIdx > filterIdx);
    }

    // ---------------------------------------------------------------- A-M5

    @Test
    public void activityFragmentResetsLoadingAndPaginatesWithCursor() throws Exception {
        String src = read("com/nexachat/feature/activity/ui/ActivityFragment.java");
        assertTrue("must attach a scroll listener for pagination",
                src.contains("binding.activityList.addOnScrollListener(")
                        && src.contains("loadNextPage();"));
        String model = read("com/nexachat/feature/activity/viewmodel/ActivityViewModel.java");
        String repository = read("com/nexachat/feature/activity/repository/ActivityRepository.java");
        assertTrue("the retained model owns pagination and cancels on final teardown",
                model.contains("load(nextCursor)") && model.contains("pageRequest.dispose()")
                        && repository.contains("api.list(PAGE_SIZE, cursor)")
                        && repository.contains("PAGE_SIZE = 30"));
        assertTrue("view recreation observes retained state without owning loading flags",
                src.contains("observe(getViewLifecycleOwner()") && !src.contains("boolean loading")
                        && !src.contains("ActivityApi") && src.contains("binding.activityList.setAdapter(null)"));
    }

    // ---------------------------------------------------------------- A-M6

    @Test
    public void openAuthorChatGuardsAgainstSavedState() throws Exception {
        for (String rel : new String[]{
                "com/nexachat/feature/feed/ui/PublicFeedFragment.java",
                "com/nexachat/feature/feed/ui/PostDetailFragment.java"}) {
            String src = read(rel);
            assertTrue(rel + " must guard navigate with isAdded/isStateSaved checks",
                    src.contains("if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved()) {")
                            && src.contains("SafeNavigation.navigateIfAt(")
                            && src.contains("R.id.chatFragment, args)"));
        }
    }

    // ---------------------------------------------------------------- A-M7

    @Test
    public void postDetailWiresShareAndPhotoHandlers() throws Exception {
        String src = read("com/nexachat/feature/feed/ui/PostDetailFragment.java");
        assertTrue("listener must override onShareToChat",
                src.contains("public void onShareToChat(@NonNull FeedRepository.Post post) {")
                        && src.contains("sharePostToChat(post);"));
        assertTrue("listener must override onOpenPhoto",
                src.contains("public void onOpenPhoto(@NonNull FeedRepository.Post post, int index) {")
                        && src.contains("openPostPhotos(post, index);"));
        assertTrue("share must delegate to ShareToChatBottomSheet",
                src.contains("private void sharePostToChat(")
                        && src.contains("ShareToChatBottomSheet.newInstance("));
        assertTrue("photo tap must delegate to the media viewer",
                src.contains("private void openPostPhotos(")
                        && src.contains("SafeNavigation.navigateIfAt(this, R.id.postDetailFragment, R.id.mediaViewerFragment, args)"));
    }

    // ---------------------------------------------------------------- A-M8

    @Test
    public void boardAndScheduledDialogsAreTrackedAndDismissed() throws Exception {
        for (String rel : new String[]{
                "com/nexachat/feature/poll/ui/PollFragment.java",
                "com/nexachat/feature/reminder/ui/ReminderFragment.java",
                "com/nexachat/feature/scheduled/ui/ScheduledMessageListSheet.java"}) {
            String src = read(rel);
            assertTrue(rel + " must own a ViewDialogTracker",
                    src.contains("ViewDialogTracker dialogTracker = new ViewDialogTracker();"));
            assertTrue(rel + " must track every shown AlertDialog",
                    src.contains("dialogTracker.track("));
            int destroyIdx = src.indexOf("public void onDestroyView()");
            int dismissIdx = src.indexOf("dialogTracker.dismissAll();", destroyIdx);
            assertTrue(rel + " must dismiss tracked dialogs in onDestroyView",
                    destroyIdx >= 0 && dismissIdx > destroyIdx);
        }
    }

    // ---------------------------------------------------------------- helpers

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

    private static String readManifest() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/AndroidManifest.xml"),
                Path.of("app/src/main/AndroidManifest.xml"),
                Path.of("android/app/src/main/AndroidManifest.xml")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing AndroidManifest.xml");
    }
}
