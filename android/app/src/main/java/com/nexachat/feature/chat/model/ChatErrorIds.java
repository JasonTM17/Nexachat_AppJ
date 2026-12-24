package com.nexachat.feature.chat.model;

import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** Maps an {@link ApiError} to its user-facing string resource id for chat/inbox. */
public final class ChatErrorIds {

    /** Server error code for the conversation pin cap. */
    public static final String ERROR_PIN_LIMIT = "PIN_LIMIT";
    /** Server error code for the per-user conversation pin limit. */
    public static final String ERROR_CONVERSATION_PIN_LIMIT = "CONVERSATION_PIN_LIMIT";

    private ChatErrorIds() {}

    @StringRes
    public static int messageId(ApiError error) {
        if (error instanceof ApiError.InvalidCredentials) {
            return R.string.error_invalid_credentials;
        }
        if (error instanceof ApiError.PhoneExists) {
            return R.string.error_phone_exists;
        }
        if (error instanceof ApiError.RateLimited) {
            return R.string.error_rate_limited;
        }
        if (error instanceof ApiError.Network) {
            return R.string.error_network;
        }
        if (error instanceof ApiError.Unknown unknown) {
            String code = unknown.getCode();
            if (AttachmentRepository.ERROR_TOO_LARGE.equals(code)) {
                return R.string.error_attachment_too_large;
            }
            if (AttachmentRepository.ERROR_MIME_NOT_ALLOWED.equals(code)) {
                return R.string.error_attachment_mime_not_allowed;
            }
            if (ERROR_PIN_LIMIT.equals(code)) {
                return R.string.error_pin_limit;
            }
            if (ERROR_CONVERSATION_PIN_LIMIT.equals(code)) {
                return R.string.error_conversation_pin_limit;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_VALIDATION_FAILED.equals(code)) {
                return R.string.error_message_validation;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_NOT_ADMIN.equals(code)) {
                return R.string.error_mention_not_admin;
            }
            if (ChatViewModel.ERROR_MESSAGE_GONE.equals(code)) {
                return R.string.reply_unavailable;
            }
            if (ChatViewModel.ERROR_RECALL_WINDOW_EXPIRED.equals(code)) {
                return R.string.recall_window_expired;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_E2EE_NOT_ENABLED.equals(code)) {
                return R.string.e2ee_send_disabled_retry;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_E2EE_KEYSET_CHANGED.equals(code)) {
                return R.string.e2ee_keyset_changed_notice;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED.equals(code)) {
                return R.string.e2ee_send_blocked_downgrade;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_E2EE_KEYSET_INVALID.equals(code)) {
                return R.string.e2ee_send_keyset_invalid;
            }
            if (com.nexachat.data.repository.MessageRepository.ERROR_NOT_MEMBER.equals(code)
                    || com.nexachat.data.repository.MessageRepository.ERROR_CONVERSATION_NOT_FOUND.equals(code)) {
                return R.string.error_not_member;
            }
        }
        return R.string.error_generic;
    }
}
