package com.nexachat.feature.chat.service;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.PhoneNormalizer;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.media.model.MediaViewerItem;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.chat.model.ChatFeedback;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.model.SharedContentUi;
import com.nexachat.feature.chat.ui.SharedContentSheet;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** View-bound attachment viewing and contact card actions. */
public final class ChatAttachmentActions {
    private final Fragment fragment;
    private final ChatViewModel viewModel;
    private final ChatFeedback feedback;
    private final ContactsRepository contactsRepository;
    private final ActivityResultLauncher<Intent> contactPicker;
    private final String conversationId;
    private final boolean bubbleMode;
    private final java.util.function.BiConsumer<String, String> openInFullApp;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private FragmentChatBinding binding;
    private boolean contactChatInFlight;

    public ChatAttachmentActions(Fragment fragment, FragmentChatBinding binding, ChatViewModel viewModel,
            ChatFeedback feedback, ContactsRepository contactsRepository,
            ActivityResultLauncher<Intent> contactPicker,
            String conversationId, boolean bubbleMode,
            java.util.function.BiConsumer<String, String> openInFullApp) {
        this.fragment = fragment;
        this.binding = binding;
        this.viewModel = viewModel;
        this.feedback = feedback;
        this.contactsRepository = contactsRepository;
        this.contactPicker = contactPicker;
        this.conversationId = conversationId;
        this.bubbleMode = bubbleMode;
        this.openInFullApp = openInFullApp;
    }

    public void detach() {
        contactChatInFlight = false;
        subscriptions.dispose();
        binding = null;
    }

    public void onPickContact() {
        // ACTION_PICK on the phone row needs no contacts permission; the
        // returned grant covers only the row the user selected.
        try {
            contactPicker.launch(new Intent(
                    Intent.ACTION_PICK,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI));
        } catch (ActivityNotFoundException ignored) {
            if (binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.contact_pick_error,
                        Snackbar.LENGTH_LONG).show();
            }
        }
    }

    public void handleContactPicked(@NonNull Uri contactUri) {
        String name = null;
        String number = null;
        String[] projection = {
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER};
        try (Cursor cursor = fragment.requireContext().getContentResolver()
                .query(contactUri, projection, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
                number = cursor.getString(1);
            }
        } catch (RuntimeException ignored) {
            // Provider revoked the one-row grant or returned a broken row.
        }
        if (binding == null || !fragment.isAdded()) {
            return;
        }
        if (number == null || number.isBlank()) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.contact_pick_error,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String phone = PhoneNormalizer.toE164(number);
        if (!SharedContent.isE164(phone)) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.contact_invalid_phone,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String displayName = SharedContent.sanitizeText(name);
        if (displayName.isEmpty()) {
            displayName = phone;
        }
        if (fragment.getChildFragmentManager().isStateSaved()
                || fragment.getChildFragmentManager().findFragmentByTag(SharedContentSheet.TAG) != null) {
            return;
        }
        SharedContentSheet.forContact(displayName, phone)
                .show(fragment.getChildFragmentManager(), SharedContentSheet.TAG);
    }

    public void onAddContact(@NonNull SharedContent.Contact contact) {
        if (fragment.isAdded() && !SharedContentUi.addContact(fragment.requireContext(), contact) && binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.contact_add_error,
                    Snackbar.LENGTH_LONG).show();
        }
    }

    public void onMessageContact(@NonNull SharedContent.Contact contact) {
        if (!fragment.isAdded() || contactChatInFlight) {
            return;
        }
        contactChatInFlight = true;
        subscriptions.add(contactsRepository.openDirectConversation(null, contact.getPhone())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    contactChatInFlight = false;
                    if (!fragment.isAdded()) {
                        return;
                    }
                    if (result instanceof Result.Success<?> success) {
                        String resolvedConversationId = (String) success.getValue();
                        if (bubbleMode) {
                            // Bubble hosts have no NavHost; open the resolved chat in the full app.
                            openInFullApp.accept(resolvedConversationId, null);
                            return;
                        }
                        if (fragment.isStateSaved()) {
                            // A state-saved fragment cannot commit another destination; hand
                            // the resolved chat to the full app instead of dropping the tap.
                            openInFullApp.accept(resolvedConversationId, null);
                            return;
                        }
                        Bundle args = new Bundle();
                        args.putString("conversationId", resolvedConversationId);
                        NavController nav;
                        try {
                            nav = NavHostFragment.findNavController(fragment);
                        } catch (IllegalStateException | IllegalArgumentException noNavHost) {
                            openInFullApp.accept(resolvedConversationId, null);
                            return;
                        }
                        if (!SafeNavigation.navigateIfAt(
                                nav, R.id.chatFragment, R.id.chatFragment, args, null)
                                && nav.getCurrentDestination() != null
                                && nav.getCurrentDestination().getId() == R.id.chatFragment) {
                            openInFullApp.accept(resolvedConversationId, null);
                        }
                    } else {
                        feedback.showComposerSnackbar(R.string.error_generic);
                    }
                }, error -> {
                    contactChatInFlight = false;
                    if (fragment.isAdded()) {
                        feedback.showComposerSnackbar(R.string.error_generic);
                    }
                }));
    }

    public void onOpenMedia(List<ChatMessage> messages, String messageId, AttachmentDto attachment) {
        if (attachment.getId() == null) return;
        if (bubbleMode) {
            // The bubble window has no NavHost for MediaViewerFragment; hand off to
            // the full app chat instead of surfacing a generic error.
            openInFullApp.accept(conversationId, null);
            return;
        }
        ArrayList<MediaViewerItem> mediaItems = new ArrayList<>();
        int initialIndex = 0;
        String senderName = null;
        long sentAtEpochMs = 0L;
        for (ChatMessage message : messages) {
            if (message.isDeleted() || message.isDecryptFailed()) {
                continue;
            }
            List<AttachmentDto> atts = message.getAttachments();
            if (atts == null) {
                continue;
            }
            for (AttachmentDto candidate : atts) {
                if (candidate.getId() == null || (!candidate.isImage() && !candidate.isVideo())) {
                    continue;
                }
                if (messageId.equals(message.getId()) && attachment.getId().equals(candidate.getId())) {
                    initialIndex = mediaItems.size();
                    senderName = message.getSenderDisplayName();
                    sentAtEpochMs = message.getCreatedAtEpochMs();
                }
                mediaItems.add(new MediaViewerItem(
                        candidate.getId(),
                        candidate.getOriginalName(),
                        candidate.getMimeType(),
                        message.getSenderDisplayName(),
                        message.getCreatedAtEpochMs()));
            }
        }
        Bundle args = new Bundle();
        args.putString("attachmentId", attachment.getId());
        args.putString("name", attachment.getOriginalName());
        args.putString("mime", attachment.getMimeType());
        if (senderName != null) {
            args.putString("sender", senderName);
            args.putLong("sentAt", sentAtEpochMs);
        }
        if (!mediaItems.isEmpty()) {
            args.putParcelableArrayList("mediaItems", mediaItems);
            args.putInt("initialIndex", initialIndex);
        }
        if (fragment.isStateSaved()) {
            // Navigation is frozen after state save; open the full-app chat rather than
            // silently swallowing the media tap.
            openInFullApp.accept(conversationId, null);
            return;
        }
        NavController nav;
        try {
            nav = NavHostFragment.findNavController(fragment);
        } catch (IllegalStateException | IllegalArgumentException noNavHost) {
            if (binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
            return;
        }
        // Repeat taps must not push a second media viewer; only a real failure on
        // the chat destination surfaces the generic error.
        if (!SafeNavigation.navigateIfAt(
                nav, R.id.chatFragment, R.id.mediaViewerFragment, args, null)
                && nav.getCurrentDestination() != null
                && nav.getCurrentDestination().getId() == R.id.chatFragment
                && binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
        }
    }

    public void onOpenFile(@NonNull String messageId, @NonNull AttachmentDto attachment) {
        subscriptions.add(
                viewModel.attachmentFile(attachment)
                        .subscribe(
                                file -> {
                                    if (!fragment.isAdded() || binding == null) return;
                                    String mime = attachment.getMimeType() == null
                                            ? "application/octet-stream"
                                            : attachment.getMimeType();
                                    com.nexachat.feature.media.ui.AttachmentViewBinder.openExternally(
                                            binding.getRoot(), file, mime);
                                },
                                error -> {
                                    if (fragment.isAdded()) {
                                        feedback.showComposerSnackbar(R.string.error_attachment_open);
                                    }
                                },
                                () -> {
                                    if (fragment.isAdded()) {
                                        feedback.showComposerSnackbar(R.string.error_attachment_open);
                                    }
                                }));
    }
}
