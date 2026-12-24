package com.nexachat.feature.inbox.adapter;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import android.content.Context;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.ContactDirectory;
import java.util.List;
import org.junit.Test;

public final class ConversationPreviewHelperAliasTest {

    private static final ContactDirectory DIRECTORY = ContactDirectory.from(List.of(
            new Contact("u-1", null, "Ngọc An", "Bé Na", null, null)));

    private static ConversationSummary direct() {
        return new ConversationSummary(
                "conversation", "DIRECT", null, "hello", "Ngọc An", null, 1L, 0, 0L,
                "Ngọc An", null, null, 0L, 0L, null, "u-1", false, null,
                false, null, false, false, false, null,
                java.util.List.of(), false, false, null);
    }

    private static ConversationSummary group() {
        return new ConversationSummary(
                "conversation", "GROUP", "Team", "hello", "Ngọc An", null, 1L, 0, 0L,
                null, null, null, 0L, 0L, null, null, false, null,
                false, null, false, false, false, null,
                java.util.List.of(), false, false, null)
                .withLastMessageSenderId("u-1");
    }

    @Test public void directInboxTitleUsesSavedAliasAndKeepsRealNameWithoutAlias() {
        Context context = mock(Context.class);
        assertEquals("Bé Na", ConversationPreviewHelper.displayTitle(context, direct(), DIRECTORY));
        assertEquals("Ngọc An", ConversationPreviewHelper.displayTitle(context, direct()));
    }

    @Test public void groupInboxPreviewPrefixesAliasForOtherSender() {
        Context context = mock(Context.class);
        assertEquals("Bé Na: hello",
                ConversationPreviewHelper.previewText(context, group(), "me", null, DIRECTORY));
        assertEquals("Ngọc An: hello",
                ConversationPreviewHelper.previewText(context, group(), "me"));
    }
}
