package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.R;
import org.junit.Test;

public final class MessageBubbleBinderTranslationTest {

    @Test
    public void permanentRefusalCodesDisableRetryAndTransientErrorsAllowRetry() {
        assertFalse(MessageBubbleBinder.isRetryableTranslationError("AI_CONSENT_REQUIRED"));
        assertFalse(MessageBubbleBinder.isRetryableTranslationError("AI_OPTED_OUT"));
        assertFalse(MessageBubbleBinder.isRetryableTranslationError("E2EE_AI_UNAVAILABLE"));
        assertFalse(MessageBubbleBinder.isRetryableTranslationError("TRANSLATION_UNSUPPORTED"));

        assertTrue(MessageBubbleBinder.isRetryableTranslationError("NETWORK"));
        assertTrue(MessageBubbleBinder.isRetryableTranslationError("TIMEOUT"));
        assertTrue(MessageBubbleBinder.isRetryableTranslationError("RATE_LIMITED"));
        assertTrue(MessageBubbleBinder.isRetryableTranslationError("UNAVAILABLE"));
        assertTrue(MessageBubbleBinder.isRetryableTranslationError(null));
    }

    @Test
    public void permanentRefusalCodesMapToDistinctUserMessages() {
        assertEquals(R.string.translation_error_opted_out,
                MessageBubbleBinder.permanentTranslationErrorRes("AI_OPTED_OUT"));
        assertEquals(R.string.translation_error_e2ee_unavailable,
                MessageBubbleBinder.permanentTranslationErrorRes("E2EE_AI_UNAVAILABLE"));
        assertEquals(R.string.translation_error_unsupported,
                MessageBubbleBinder.permanentTranslationErrorRes("TRANSLATION_UNSUPPORTED"));
        assertEquals(R.string.translation_error_generic,
                MessageBubbleBinder.permanentTranslationErrorRes("OTHER"));
    }
}
