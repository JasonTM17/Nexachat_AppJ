package com.nexachat.feature.feed.ui;


import com.nexachat.feature.feed.model.AuthorProfileSheetPolicy;
import com.nexachat.feature.feed.model.FeedFriendRules;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.model.ProfilePhotoViewerRules;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.FragmentManager;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.fragment.NavHostFragment;
import com.nexachat.R;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.Contact;
import com.nexachat.databinding.SheetAuthorProfileBinding;
import com.nexachat.feature.contacts.ui.ContactAliasDialog;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import javax.inject.Inject;

/**
 * Bottom sheet showing a feed author's public profile, post count,
 * filter-by-author shortcut, and direct Chat / Voice / Video call actions.
 */
@AndroidEntryPoint
public final class AuthorProfileSheetFragment extends NexaBottomSheetFragment {

    public static final String TAG = "author_profile_sheet";
    public static final String RESULT_FILTER_AUTHOR = "feed_filter_author";
    public static final String RESULT_FRIEND_REQUESTED = "author_friend_requested";
    public static final String EXTRA_AUTHOR_ID = "authorId";
    public static final String EXTRA_AUTHOR_NAME = "authorName";

    private static final String ARG_AUTHOR_ID = "authorId";
    private static final String ARG_DISPLAY_NAME = "displayName";
    private static final String ARG_AVATAR_URL = "avatarUrl";
    private static final String ARG_IS_MINE = "isMine";
    private static final String ARG_SHOW_FILTER = "showFilter";
    private static final String ARG_SHOW_MESSAGE = "showMessage";

    @Inject public FeedRepository feedRepository;
    @Inject public ContactsRepository contactsRepository;

    private final CompositeDisposable disposables = new CompositeDisposable();
    private SheetAuthorProfileBinding binding;
    private String authorId = "";
    @Nullable private String resolvedName;
    @Nullable private String aliasName;
    @Nullable private AlertDialog aliasDialog;
    @Nullable private String currentCoverUrl;
    @Nullable private String currentAvatarUrl;
    private boolean actionInFlight;
    private boolean friendRequestInFlight;
    private boolean addContactInFlight;
    private boolean selfProfile;
    private boolean isContact;
    private boolean contactStateKnown;
    private FeedRepository.Friendship friendship = FeedRepository.Friendship.UNKNOWN;

    @NonNull
    public static AuthorProfileSheetFragment newInstance(
            @NonNull String authorId,
            @Nullable String displayName,
            @Nullable String avatarUrl,
            boolean isMine) {
        return newInstance(authorId, displayName, avatarUrl, isMine, true);
    }

    /**
     * @param showFilterPosts false when opened outside the feed (for example
     *                        from a chat header), where post filtering has no
     *                        destination to act on.
     */
    @NonNull
    public static AuthorProfileSheetFragment newInstance(
            @NonNull String authorId,
            @Nullable String displayName,
            @Nullable String avatarUrl,
            boolean isMine,
            boolean showFilterPosts) {
        return newInstance(authorId, displayName, avatarUrl, isMine, showFilterPosts, true);
    }

    /**
     * @param showMessage false when the sheet is opened from inside the direct
     *                    chat with this peer: Message would only bounce back to
     *                    the same conversation, so the action is hidden there.
     */
    @NonNull
    public static AuthorProfileSheetFragment newInstance(
            @NonNull String authorId,
            @Nullable String displayName,
            @Nullable String avatarUrl,
            boolean isMine,
            boolean showFilterPosts,
            boolean showMessage) {
        AuthorProfileSheetFragment sheet = new AuthorProfileSheetFragment();
        Bundle args = new Bundle();
        args.putString(ARG_AUTHOR_ID, authorId);
        args.putString(ARG_DISPLAY_NAME, displayName);
        args.putString(ARG_AVATAR_URL, avatarUrl);
        args.putBoolean(ARG_IS_MINE, isMine);
        args.putBoolean(ARG_SHOW_FILTER, showFilterPosts);
        args.putBoolean(ARG_SHOW_MESSAGE, showMessage);
        sheet.setArguments(args);
        return sheet;
    }

    /** Opens the peer sheet from a direct chat where Message has no new destination. */
    @NonNull
    public static AuthorProfileSheetFragment forDirectChatPeer(
            @NonNull String authorId,
            @Nullable String displayName,
            @Nullable String avatarUrl) {
        return newInstance(authorId, displayName, avatarUrl, false, false, false);
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetAuthorProfileBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applySheetInsets(view);
        ViewCompat.setAccessibilityHeading(binding.authorProfileName, true);

        Bundle args = getArguments();
        authorId = args == null ? "" : args.getString(ARG_AUTHOR_ID, "");
        resolvedName = args == null ? null : args.getString(ARG_DISPLAY_NAME);
        String initialAvatar = args == null ? null : args.getString(ARG_AVATAR_URL);
        boolean isMine = args != null && args.getBoolean(ARG_IS_MINE, false);
        boolean showFilter = args == null || args.getBoolean(ARG_SHOW_FILTER, true);
        boolean showMessage = args == null || args.getBoolean(ARG_SHOW_MESSAGE, true);
        selfProfile = isMine;

        renderHeader(resolvedName, initialAvatar);
        binding.authorProfileMessage.setVisibility(
                isMine || !showMessage ? View.GONE : View.VISIBLE);
        binding.authorProfileCallRow.setVisibility(isMine ? View.GONE : View.VISIBLE);
        binding.authorProfileFilter.setVisibility(
                isMine || !showFilter ? View.GONE : View.VISIBLE);
        binding.authorProfileAddContact.setVisibility(View.GONE);
        binding.authorProfileAlias.setVisibility(View.GONE);
        applyCallRowLayout();
        if (!isMine) {
            bindAddFriend();
        }

        binding.authorProfileFilter.setOnClickListener(ignored -> {
            Bundle result = new Bundle();
            result.putString(EXTRA_AUTHOR_ID, authorId);
            result.putString(EXTRA_AUTHOR_NAME, resolvedName);
            getParentFragmentManager().setFragmentResult(RESULT_FILTER_AUTHOR, result);
            dismissAllowingStateLoss();
        });
        binding.authorProfileMessage.setOnClickListener(ignored -> openChat());
        binding.authorProfileVoiceCall.setOnClickListener(ignored -> startCall(CallMediaType.AUDIO));
        binding.authorProfileVideoCall.setOnClickListener(ignored -> startCall(CallMediaType.VIDEO));
        binding.authorProfileAddContact.setOnClickListener(ignored -> addContact());
        binding.authorProfileAlias.setOnClickListener(ignored -> openAliasDialog());

        loadProfile();
    }

    /**
     * Side-by-side call buttons cannot fit their icons and labels at large
     * type on a narrow screen, so they stack into full-width rows instead.
     */
    private void applyCallRowLayout() {
        if (binding == null) {
            return;
        }
        Configuration config = getResources().getConfiguration();
        boolean stack = config.fontScale >= 1.3f || config.screenWidthDp < 330;
        binding.authorProfileCallRow.setOrientation(
                stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams voice =
                (LinearLayout.LayoutParams) binding.authorProfileVoiceCall.getLayoutParams();
        LinearLayout.LayoutParams video =
                (LinearLayout.LayoutParams) binding.authorProfileVideoCall.getLayoutParams();
        int gap = getResources().getDimensionPixelSize(R.dimen.space_sm);
        if (stack) {
            voice.width = ViewGroup.LayoutParams.MATCH_PARENT;
            voice.weight = 0f;
            video.width = ViewGroup.LayoutParams.MATCH_PARENT;
            video.weight = 0f;
            video.setMarginStart(0);
            video.topMargin = gap;
        } else {
            voice.width = 0;
            voice.weight = 1f;
            video.width = 0;
            video.weight = 1f;
            video.setMarginStart(gap);
            video.topMargin = 0;
        }
        binding.authorProfileVoiceCall.setLayoutParams(voice);
        binding.authorProfileVideoCall.setLayoutParams(video);
    }

    private void loadProfile() {
        if (authorId.isBlank()) {
            showError(R.string.feed_author_unavailable);
            return;
        }
        binding.authorProfileProgress.setVisibility(View.VISIBLE);
        binding.authorProfileError.setVisibility(View.GONE);
        disposables.add(feedRepository.getAuthorProfile(authorId)
                .onErrorResumeNext(feedError -> contactsRepository.getUserById(authorId)
                        .map(result -> {
                            if (result instanceof Result.Success<?> success
                                    && success.getValue() instanceof com.nexachat.core.network.dto.UserDto user) {
                                return new FeedRepository.AuthorProfile(
                                        user.getId(), user.getDisplayName(), user.getAvatarUrl(),
                                        user.getBio(), user.getCoverUrl(), 0L);
                            }
                            throw new IllegalStateException(feedError);
                        }))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(profile -> {
                    if (binding == null) {
                        return;
                    }
                    binding.authorProfileProgress.setVisibility(View.GONE);
                    resolvedName = profile.displayName();
                    binding.authorCover.bind(profile.coverUrl());
                    currentCoverUrl = profile.coverUrl();
                    renderHeader(profile.displayName(), profile.avatarUrl());
                    if (profile.friendship() != FeedRepository.Friendship.UNKNOWN) {
                        applyFriendship(profile.friendship());
                    }
                    if (profile.bio() != null && !profile.bio().isBlank()) {
                        binding.authorProfileBio.setText(profile.bio());
                        binding.authorProfileBio.setVisibility(View.VISIBLE);
                    }
                    int count = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, profile.postCount()));
                    binding.authorProfilePostCount.setText(getResources().getQuantityString(
                            R.plurals.feed_author_post_count, count, count));
                    binding.authorProfilePostCount.setVisibility(View.VISIBLE);
                }, error -> {
                    if (binding == null) {
                        return;
                    }
                    binding.authorProfileProgress.setVisibility(View.GONE);
                    showError(R.string.feed_author_unavailable);
                }));
    }

    /**
     * Wires Add Friend to the pairwise friend-request route. The author profile reports
     * the relationship so re-opening the sheet shows the same pending/friends state; the
     * contacts cache is only a fallback when the profile payload has no friendship field.
     */
    private void bindAddFriend() {
        if (authorId.isBlank() || binding == null) {
            return;
        }
        if (friendship != FeedRepository.Friendship.UNKNOWN) {
            renderFriendship(friendship);
        }
        binding.authorProfileAddFriend.setOnClickListener(button -> onAddFriendClicked());
        // The shared cache may still be cold when a profile opens from Feed,
        // Chat or Activity; refreshing it also brings this peer's saved alias.
        disposables.add(contactsRepository.contacts()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ignored -> { }, ignored -> {
                    if (binding != null && !contactStateKnown) {
                        applyContact(null, true);
                    }
                }));
        disposables.add(contactsRepository.getContactsFlow()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(optional -> {
                    if (binding == null || optional == null || optional.isEmpty()) {
                        return;
                    }
                    Contact match = null;
                    for (Contact contact : optional.get()) {
                        if (contact != null && authorId.equals(contact.getUserId())) {
                            match = contact;
                            break;
                        }
                    }
                    applyContact(match, true);
                }, ignored -> {
                    if (binding == null) {
                        return;
                    }
                    applyContact(null, true);
                }));
    }

    /** Folds the contact row (membership + owner alias) into header and actions. */
    private void applyContact(@Nullable Contact contact, boolean known) {
        if (binding == null) {
            return;
        }
        isContact = contact != null;
        contactStateKnown = known;
        aliasName = contact == null ? null : cleanAlias(contact.getAliasName());
        renderAddContact();
        renderAliasAction();
        renderHeader(resolvedName, currentAvatarUrl);
        if (friendship == FeedRepository.Friendship.UNKNOWN) {
            applyFriendship(isContact ? FeedRepository.Friendship.FRIENDS
                    : FeedRepository.Friendship.NONE);
        }
    }

    private void renderAliasAction() {
        if (binding == null) {
            return;
        }
        boolean visible = !selfProfile && isContact;
        binding.authorProfileAlias.setVisibility(visible ? View.VISIBLE : View.GONE);
        binding.authorProfileAlias.setEnabled(visible);
        if (visible) {
            binding.authorProfileAlias.setText(aliasName != null
                    ? R.string.contact_alias_edit : R.string.contact_alias_set);
        }
    }

    private void openAliasDialog() {
        if (binding == null || authorId.isBlank() || !isContact
                || (aliasDialog != null && aliasDialog.isShowing())) {
            return;
        }
        AlertDialog shown = ContactAliasDialog.show(
                this, contactsRepository, authorId, aliasName, updated -> {
                    if (binding == null) {
                        return;
                    }
                    isContact = true;
                    contactStateKnown = true;
                    aliasName = cleanAlias(updated.getAliasName());
                    renderAliasAction();
                    renderHeader(resolvedName, currentAvatarUrl);
                    Toast.makeText(requireContext(), R.string.contact_alias_saved,
                            Toast.LENGTH_SHORT).show();
                });
        if (shown != null) {
            aliasDialog = shown;
        }
    }

    @Nullable
    private static String cleanAlias(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Explicitly saves this person to the owner's contacts without sending a friend request. */
    private void addContact() {
        if (binding == null || authorId.isBlank() || addContactInFlight || isContact) {
            return;
        }
        addContactInFlight = true;
        renderAddContact();
        binding.authorProfileError.setVisibility(View.GONE);
        disposables.add(contactsRepository.addContactByUserId(authorId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    addContactInFlight = false;
                    if (binding == null) {
                        return;
                    }
                    if (result instanceof Result.Success<?>) {
                        isContact = true;
                        renderAddContact();
                        Toast.makeText(requireContext(), R.string.contact_added, Toast.LENGTH_SHORT)
                                .show();
                        return;
                    }
                    renderAddContact();
                    ApiError error = result instanceof Result.Failure<?> failure
                            ? failure.getError() : null;
                    showError(addContactFailureMessage(error));
                }, error -> {
                    addContactInFlight = false;
                    if (binding == null) {
                        return;
                    }
                    renderAddContact();
                    showError(addContactFailureMessage(new ApiError.Network(error.getMessage())));
                }));
    }

    private void renderAddContact() {
        if (binding == null) {
            return;
        }
        boolean visible = !selfProfile && contactStateKnown && !isContact;
        binding.authorProfileAddContact.setVisibility(visible ? View.VISIBLE : View.GONE);
        binding.authorProfileAddContact.setEnabled(visible && !addContactInFlight);
    }

    private static int addContactFailureMessage(@Nullable ApiError error) {
        if (error instanceof ApiError.PhoneExists
                || (error instanceof ApiError.Unknown unknown
                        && "ALREADY_CONTACT".equals(unknown.getCode()))) {
            return R.string.error_already_contact;
        }
        if (error instanceof ApiError.RateLimited) {
            return R.string.error_rate_limited;
        }
        if (error instanceof ApiError.Network) {
            return R.string.error_network;
        }
        return R.string.error_generic;
    }

    private void onAddFriendClicked() {
        if (friendship == FeedRepository.Friendship.INCOMING_PENDING) {
            openActivity();
            return;
        }
        requestFriend();
    }

    /** "Respond in Activity" opens the Activity destination instead of being a dead-end button. */
    private void openActivity() {
        NavController nav;
        try {
            nav = NavHostFragment.findNavController(this);
        } catch (IllegalStateException noNavHost) {
            return;
        }
        NavDestination current = nav.getCurrentDestination();
        int currentId = current == null ? 0 : current.getId();
        dismissAllowingStateLoss();
        if (currentId != R.id.activityFragment) {
            nav.navigate(R.id.activityFragment);
        }
    }

    private void requestFriend() {
        if (binding == null || friendRequestInFlight || authorId.isBlank()
                || !FeedFriendRules.canRequest(friendship)) {
            return;
        }
        friendRequestInFlight = true;
        binding.authorProfileAddFriend.setEnabled(false);
        binding.authorProfileError.setVisibility(View.GONE);
        disposables.add(feedRepository.requestFriend(authorId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    friendRequestInFlight = false;
                    if (binding == null) {
                        return;
                    }
                    applyFriendship(result);
                    if (result == FeedRepository.Friendship.OUTGOING_PENDING
                            || result == FeedRepository.Friendship.FRIENDS) {
                        getParentFragmentManager().setFragmentResult(
                                RESULT_FRIEND_REQUESTED, new Bundle());
                    }
                }, error -> {
                    friendRequestInFlight = false;
                    if (binding == null) {
                        return;
                    }
                    renderFriendship(friendship);
                    showError(friendFailureMessage(FeedFriendRules.failureFor(error)));
                }));
    }

    private void applyFriendship(FeedRepository.Friendship next) {
        if (binding == null || next == FeedRepository.Friendship.UNKNOWN) {
            return;
        }
        friendship = next;
        if (next == FeedRepository.Friendship.FRIENDS) {
            isContact = true;
            renderAddContact();
            renderAliasAction();
        }
        renderFriendship(next);
    }

    private void renderFriendship(FeedRepository.Friendship state) {
        if (binding == null) {
            return;
        }
        FeedFriendRules.ButtonState buttonState = FeedFriendRules.buttonFor(state);
        if (buttonState == FeedFriendRules.ButtonState.HIDDEN
                || buttonState == FeedFriendRules.ButtonState.FRIENDS) {
            // A mutual friend already has Message as the primary action; a
            // disabled "Friends" block only added visual noise.
            binding.authorProfileAddFriend.setVisibility(View.GONE);
            return;
        }
        binding.authorProfileAddFriend.setVisibility(View.VISIBLE);
        binding.authorProfileAddFriend.setEnabled(
                (buttonState == FeedFriendRules.ButtonState.ADD && !friendRequestInFlight)
                        || buttonState == FeedFriendRules.ButtonState.RESPOND_IN_ACTIVITY);
        switch (buttonState) {
            case ADD -> binding.authorProfileAddFriend.setText(R.string.feed_author_add_friend);
            case REQUEST_SENT ->
                    binding.authorProfileAddFriend.setText(R.string.feed_author_request_sent);
            case RESPOND_IN_ACTIVITY ->
                    binding.authorProfileAddFriend.setText(R.string.feed_author_request_respond);
            case FRIENDS -> binding.authorProfileAddFriend.setText(R.string.feed_author_friends);
            case HIDDEN -> { /* handled above */ }
        }
    }

    private static int friendFailureMessage(FeedFriendRules.Failure failure) {
        return switch (failure) {
            case RATE_LIMITED -> R.string.feed_author_friend_request_rate_limited;
            case UNAVAILABLE -> R.string.feed_author_friend_request_unavailable;
            case GENERIC -> R.string.feed_author_friend_request_failed;
        };
    }

    private void renderHeader(@Nullable String name, @Nullable String avatarUrl) {
        String safeName = name == null ? "" : name;
        String preferred = preferredName();
        binding.authorProfileName.setText(preferred);
        boolean showRealName = aliasName != null && !aliasName.isBlank()
                && !safeName.isBlank() && !aliasName.equals(safeName);
        binding.authorProfileRealName.setText(safeName);
        binding.authorProfileRealName.setVisibility(showRealName ? View.VISIBLE : View.GONE);
        binding.authorProfileAvatar.setName(preferred);
        binding.authorProfileAvatar.setAvatarUrl(avatarUrl);
        binding.authorProfileAvatar.setOnlineStatus(null);
        currentAvatarUrl = avatarUrl;
        bindPhotoViewerTaps();
    }

    @NonNull
    private String preferredName() {
        if (aliasName != null && !aliasName.isBlank()) {
            return aliasName;
        }
        return resolvedName == null ? "" : resolvedName;
    }

    /**
     * Cover and avatar open the fullscreen viewer only when the media URL
     * policy resolves them; without a photo the views stay inert so a tap can
     * never open an empty viewer. Works the same on the own-profile sheet.
     */
    private void bindPhotoViewerTaps() {
        if (binding == null) {
            return;
        }
        boolean hasCover = ProfilePhotoViewerRules.canOpen(
                currentCoverUrl, path -> AppConfig.absoluteMediaUrl(path));
        if (hasCover) {
            binding.authorCover.setClickable(true);
            binding.authorCover.setFocusable(true);
            binding.authorCover.setOnClickListener(
                    v -> openPhotoViewer(ProfilePhotoViewerRules.PhotoKind.COVER));
            binding.authorCover.setContentDescription(
                    photoActionDescription(ProfilePhotoViewerRules.PhotoKind.COVER));
        } else {
            binding.authorCover.setOnClickListener(null);
            binding.authorCover.setClickable(false);
            binding.authorCover.setFocusable(false);
            binding.authorCover.setContentDescription(getString(R.string.profile_cover));
        }
        boolean hasAvatar = ProfilePhotoViewerRules.canOpen(
                currentAvatarUrl, path -> AppConfig.absoluteMediaUrl(path));
        if (hasAvatar) {
            binding.authorProfileAvatar.setClickable(true);
            binding.authorProfileAvatar.setFocusable(true);
            binding.authorProfileAvatar.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            binding.authorProfileAvatar.setOnClickListener(
                    v -> openPhotoViewer(ProfilePhotoViewerRules.PhotoKind.AVATAR));
            binding.authorProfileAvatar.setContentDescription(
                    photoActionDescription(ProfilePhotoViewerRules.PhotoKind.AVATAR));
        } else {
            binding.authorProfileAvatar.setOnClickListener(null);
            binding.authorProfileAvatar.setClickable(false);
            binding.authorProfileAvatar.setFocusable(false);
            binding.authorProfileAvatar.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            binding.authorProfileAvatar.setContentDescription(preferredName());
        }
    }

    private String photoActionDescription(ProfilePhotoViewerRules.PhotoKind kind) {
        String name = preferredName().trim();
        boolean cover = kind == ProfilePhotoViewerRules.PhotoKind.COVER;
        if (name.isEmpty()) {
            return getString(cover
                    ? R.string.cd_profile_photo_cover : R.string.cd_profile_photo_avatar);
        }
        return getString(cover
                ? R.string.cd_profile_photo_cover_named : R.string.cd_profile_photo_avatar_named,
                name);
    }

    private void openPhotoViewer(@NonNull ProfilePhotoViewerRules.PhotoKind tapped) {
        if (binding == null) {
            return;
        }
        List<ProfilePhotoViewerRules.GalleryPhoto> gallery = ProfilePhotoViewerRules.buildGallery(
                currentCoverUrl, currentAvatarUrl, path -> AppConfig.absoluteMediaUrl(path));
        int startIndex = ProfilePhotoViewerRules.startIndex(gallery, tapped);
        if (startIndex < 0) {
            return;
        }
        FragmentManager manager = getParentFragmentManager();
        if (manager.isStateSaved()
                || manager.findFragmentByTag(ProfilePhotoViewerDialogFragment.TAG) != null) {
            return;
        }
        ProfilePhotoViewerDialogFragment.newInstance(resolvedName, gallery, startIndex)
                .show(manager, ProfilePhotoViewerDialogFragment.TAG);
    }

    private void openChat() {
        openConversationAndRun(conversationId -> {
            if (!isAdded() || getParentFragmentManager().isStateSaved()) {
                return;
            }
            NavController nav = null;
            try {
                nav = NavHostFragment.findNavController(this);
            } catch (IllegalStateException noNavHost) {
                // Treated as unavailable below so the sheet shows an error, never a no-op.
            }
            NavDestination destination = nav == null ? null : nav.getCurrentDestination();
            int destinationId = destination == null ? 0 : destination.getId();
            AuthorProfileSheetPolicy.ChatAction action =
                    AuthorProfileSheetPolicy.afterConversationOpened(
                            nav != null, destinationId, R.id.chatFragment);
            if (action == AuthorProfileSheetPolicy.ChatAction.ERROR) {
                showError(R.string.feed_open_chat_error);
                return;
            }
            if (action == AuthorProfileSheetPolicy.ChatAction.DISMISS) {
                dismissAllowingStateLoss();
                return;
            }
            Bundle args = new Bundle();
            args.putString("conversationId", conversationId);
            dismissAllowingStateLoss();
            nav.navigate(R.id.chatFragment, args);
        });
    }

    private void startCall(@NonNull CallMediaType mediaType) {
        openConversationAndRun(conversationId -> {
            if (!isAdded() || getParentFragmentManager().isStateSaved()) {
                return;
            }
            Context context = getContext();
            if (context == null) {
                return;
            }
            dismissAllowingStateLoss();
            CallLauncher.start(
                    context,
                    conversationId,
                    authorId,
                    preferredName(),
                    null,
                    mediaType);
        });
    }

    private void openConversationAndRun(@NonNull java.util.function.Consumer<String> onReady) {
        if (actionInFlight || binding == null || authorId.isBlank()) {
            return;
        }
        actionInFlight = true;
        setActionsEnabled(false);
        binding.authorProfileProgress.setVisibility(View.VISIBLE);
        binding.authorProfileError.setVisibility(View.GONE);
        disposables.add(contactsRepository.openDirectConversation(authorId, null)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    actionInFlight = false;
                    if (binding == null) {
                        return;
                    }
                    binding.authorProfileProgress.setVisibility(View.GONE);
                    setActionsEnabled(true);
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof String conversationId) {
                        onReady.accept(conversationId);
                    } else {
                        showError(R.string.feed_open_chat_error);
                    }
                }, error -> {
                    actionInFlight = false;
                    if (binding == null) {
                        return;
                    }
                    binding.authorProfileProgress.setVisibility(View.GONE);
                    setActionsEnabled(true);
                    showError(R.string.feed_open_chat_error);
                }));
    }

    private void setActionsEnabled(boolean enabled) {
        binding.authorProfileFilter.setEnabled(enabled);
        binding.authorProfileMessage.setEnabled(enabled);
        binding.authorProfileVoiceCall.setEnabled(enabled);
        binding.authorProfileVideoCall.setEnabled(enabled);
    }

    private void showError(int messageRes) {
        binding.authorProfileError.setText(messageRes);
        binding.authorProfileError.setVisibility(View.VISIBLE);
    }

    @Override
    public void onDestroyView() {
        if (aliasDialog != null) {
            aliasDialog.dismiss();
            aliasDialog = null;
        }
        disposables.clear();
        actionInFlight = false;
        friendRequestInFlight = false;
        addContactInFlight = false;
        aliasName = null;
        isContact = false;
        contactStateKnown = false;
        binding = null;
        super.onDestroyView();
    }
}
