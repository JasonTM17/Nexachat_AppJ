package com.nexachat.feature.inbox.adapter;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.R;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.inbox.model.InboxPreviewKind;
import org.junit.Test;
public final class ConversationPreviewHelperTest {

    @Test
    public void directTextPreviewPreservesMessageContent() {
        Context context = mock(Context.class);
        ConversationSummary conversation = conversation("DIRECT", null, "hello there", null, false);

        assertEquals("hello there", ConversationPreviewHelper.previewText(context, conversation, "me"));
        assertEquals(InboxPreviewKind.TEXT, ConversationPreviewHelper.previewKind(conversation));
    }

    @Test
    public void groupPreviewPrefixesSenderButDirectPreviewDoesNot() {
        Context context = mock(Context.class);
        ConversationSummary group = conversation("GROUP", "Team", "hello", "Mai", false);
        ConversationSummary direct = conversation("DIRECT", null, "hello", "Mai", false);

        assertEquals("Mai: hello", ConversationPreviewHelper.previewText(context, group, "me"));
        assertEquals("hello", ConversationPreviewHelper.previewText(context, direct, "me"));
    }

    @Test
    public void ownDirectPreviewUsesYouPrefixWhilePeerDirectStaysPlain() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.inbox_preview_you), any()))
                .thenAnswer(invocation -> "You: " + invocation.getArgument(1));
        ConversationSummary own = conversation("DIRECT", null, "hello there", "Me", false)
                .withLastMessageSenderId("me");
        ConversationSummary peer = conversation("DIRECT", null, "hello there", "Mai", false)
                .withLastMessageSenderId("peer-1");

        assertEquals("You: hello there", ConversationPreviewHelper.previewText(context, own, "me"));
        assertEquals("hello there", ConversationPreviewHelper.previewText(context, peer, "me"));
        assertEquals(InboxPreviewKind.TEXT, ConversationPreviewHelper.previewKind(own));
        // Without the resolved sender identity the helper never guesses the author.
        assertEquals("hello there", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null, "hello there", "Me", false), "me"));
        assertEquals("hello there", ConversationPreviewHelper.previewText(context, own, null));
    }

    @Test
    public void ownGroupPreviewUsesYouPrefixWhileOtherMembersKeepSenderLabel() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.inbox_preview_you), any()))
                .thenAnswer(invocation -> "You: " + invocation.getArgument(1));
        ConversationSummary own = conversation("GROUP", "Team", "hello", "Me", false)
                .withLastMessageSenderId("me");
        ConversationSummary other = conversation("GROUP", "Team", "hello", "Mai", false)
                .withLastMessageSenderId("peer-1");
        ConversationSummary legacy = conversation("GROUP", "Team", "hello", "Mai", false);

        assertEquals("You: hello", ConversationPreviewHelper.previewText(context, own, "me"));
        assertEquals("Mai: hello", ConversationPreviewHelper.previewText(context, other, "me"));
        assertEquals("Mai: hello", ConversationPreviewHelper.previewText(context, legacy, "me"));
    }

    @Test
    public void ownMediaCallAndSharedPreviewsKeepYouPrefix() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.inbox_preview_you), any()))
                .thenAnswer(invocation -> "You: " + invocation.getArgument(1));
        when(context.getString(R.string.inbox_preview_photo)).thenReturn("Photo");
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        when(context.getString(R.string.shared_location_title)).thenReturn("Shared location");
        when(context.getString(eq(R.string.call_log_outgoing_completed), any()))
                .thenReturn("Outgoing call · 0:42");

        ConversationSummary photo = conversation("DIRECT", null, "IMAGE|photo.jpg", null, false)
                .withLastMessageSenderId("me");
        ConversationSummary captionlessVoice = conversation(
                "DIRECT", null, "", null, false, "AUDIO").withLastMessageSenderId("me");
        ConversationSummary call = conversation(
                "GROUP", "Team", "CALL|COMPLETED|42|me", "Me", false).withLastMessageSenderId("me");
        ConversationSummary location = conversation(
                "DIRECT", null, "nexachat:loc:v1 21.0278,105.8342 Home", null, false, "TEXT")
                .withLastMessageSenderId("me");

        assertEquals("You: Photo", ConversationPreviewHelper.previewText(context, photo, "me"));
        assertEquals("You: Voice message",
                ConversationPreviewHelper.previewText(context, captionlessVoice, "me"));
        assertEquals("You: Outgoing call · 0:42",
                ConversationPreviewHelper.previewText(context, call, "me"));
        assertEquals("You: Home", ConversationPreviewHelper.previewText(context, location, "me"));
        assertEquals(InboxPreviewKind.PHOTO, ConversationPreviewHelper.previewKind(photo));
        assertEquals(InboxPreviewKind.VOICE, ConversationPreviewHelper.previewKind(captionlessVoice));
        assertEquals(InboxPreviewKind.CALL, ConversationPreviewHelper.previewKind(call));
    }

    @Test
    public void ownSystemDeletedEncryptedAndDraftPreviewsStayUnprefixed() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.inbox_preview_you), any()))
                .thenAnswer(invocation -> "You: " + invocation.getArgument(1));
        when(context.getString(R.string.message_deleted)).thenReturn("Message deleted");
        when(context.getString(R.string.e2ee_message_placeholder)).thenReturn("Encrypted message");
        when(context.getString(eq(R.string.inbox_preview_draft), any()))
                .thenAnswer(invocation -> "Draft: " + invocation.getArgument(1));
        when(context.getString(R.string.system_event_e2ee_enabled, "An"))
                .thenReturn("An turned on end-to-end encryption");

        ConversationSummary system = conversation(
                "GROUP", "Team", "An turned on end-to-end encryption", "An", false, "SYSTEM")
                .withLastMessageSenderId("me");
        ConversationSummary deleted = conversation("DIRECT", null, "IMAGE|old.jpg", null, true)
                .withLastMessageSenderId("me");
        ConversationSummary encrypted = encryptedConversation("ciphertext", "me");
        ConversationSummary withDraft = conversation("DIRECT", null, "hello there", null, false)
                .withLastMessageSenderId("me");

        assertEquals("An turned on end-to-end encryption",
                ConversationPreviewHelper.previewText(context, system, "me"));
        assertEquals("Message deleted", ConversationPreviewHelper.previewText(context, deleted, "me"));
        assertEquals("Encrypted message",
                ConversationPreviewHelper.previewText(context, encrypted, "me"));
        assertEquals("Draft: later",
                ConversationPreviewHelper.previewText(context, withDraft, "me", "later"));
        assertEquals("You: hello there",
                ConversationPreviewHelper.previewText(context, withDraft, "me", null));
    }

    @Test
    public void mediaMarkersUseLocalizedLabels() {
        Context context = mock(Context.class);
        when(context.getString(R.string.inbox_preview_photo)).thenReturn("Photo");
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        when(context.getString(R.string.inbox_preview_file)).thenReturn("File");

        assertEquals("Photo", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null, "IMAGE|photo.jpg", null, false), "me"));
        assertEquals("Voice message", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null, "VOICE|clip.m4a", null, false), "me"));
        assertEquals("File", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null, "FILE|report.pdf", null, false), "me"));
    }

    @Test
    public void deletedMessageUsesDeletedLabelAndTextKind() {
        Context context = mock(Context.class);
        when(context.getString(R.string.message_deleted)).thenReturn("Message deleted");
        ConversationSummary deleted = conversation("DIRECT", null, "IMAGE|old.jpg", null, true);

        assertEquals("Message deleted", ConversationPreviewHelper.previewText(context, deleted, "me"));
        assertEquals(InboxPreviewKind.TEXT, ConversationPreviewHelper.previewKind(deleted));
    }

    @Test
    public void displayTitleUsesResolvedNameAndLocalizedFallback() {
        Context context = mock(Context.class);
        when(context.getString(R.string.chat_title)).thenReturn("Chat");

        assertEquals("Project room", ConversationPreviewHelper.displayTitle(
                context, conversation("GROUP", "Project room", null, null, false)));
        assertEquals("Chat", ConversationPreviewHelper.displayTitle(
                context, conversation("DIRECT", null, null, null, false)));
    }

    @Test
    public void systemLastMessageLocalizesWithoutGroupSenderPrefix() {
        Context context = mock(Context.class);
        when(context.getString(R.string.system_event_e2ee_enabled, "An"))
                .thenReturn("An turned on end-to-end encryption");
        ConversationSummary group = conversation(
                "GROUP", "Team", "An turned on end-to-end encryption", "An",
                false, "SYSTEM");

        assertEquals("An turned on end-to-end encryption",
                ConversationPreviewHelper.previewText(context, group, "me"));
    }

    @Test
    public void textMessageWithSystemLikeWordingStaysRawWithPrefix() {
        Context context = mock(Context.class);
        ConversationSummary group = conversation(
                "GROUP", "Team", "An added Binh", "An", false, "TEXT");

        assertEquals("An: An added Binh",
                ConversationPreviewHelper.previewText(context, group, "me"));
    }

    @Test
    public void systemTypedCallLogStillResolvesDirectionAndPrefix() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.call_log_outgoing_completed), any()))
                .thenReturn("Outgoing call · 0:42");
        ConversationSummary group = conversation(
                "GROUP", "Team", "CALL|COMPLETED|42|me", "An", false, "SYSTEM");

        assertEquals("An: Outgoing call · 0:42",
                ConversationPreviewHelper.previewText(context, group, "me"));
    }

    @Test
    public void typedMediaPreviewsUseLocalizedLabelsWithGroupPrefix() {
        Context context = mock(Context.class);
        when(context.getString(R.string.inbox_preview_photo)).thenReturn("Photo");
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        when(context.getString(R.string.inbox_preview_file)).thenReturn("File");

        ConversationSummary image = conversation(
                "GROUP", "Team", "photo_1.webp", "Mai", false, "IMAGE");
        ConversationSummary video = conversation(
                "GROUP", "Team", "clip_2.mp4", "Mai", false, "VIDEO");
        ConversationSummary audio = conversation(
                "GROUP", "Team", "voice_3.m4a", "Mai", false, "AUDIO");
        ConversationSummary file = conversation(
                "GROUP", "Team", "report.pdf", "Mai", false, "FILE");

        assertEquals("Mai: Photo", ConversationPreviewHelper.previewText(context, image, "me"));
        assertEquals("Mai: Photo", ConversationPreviewHelper.previewText(context, video, "me"));
        assertEquals("Mai: Voice message", ConversationPreviewHelper.previewText(context, audio, "me"));
        assertEquals("Mai: File", ConversationPreviewHelper.previewText(context, file, "me"));
        assertEquals(InboxPreviewKind.PHOTO, ConversationPreviewHelper.previewKind(image));
        assertEquals(InboxPreviewKind.PHOTO, ConversationPreviewHelper.previewKind(video));
        assertEquals(InboxPreviewKind.VOICE, ConversationPreviewHelper.previewKind(audio));
        assertEquals(InboxPreviewKind.FILE, ConversationPreviewHelper.previewKind(file));
    }

    @Test
    public void typedMediaPreviewHasNoPrefixInDirectChat() {
        Context context = mock(Context.class);
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        ConversationSummary audio = conversation(
                "DIRECT", null, "voice_9.m4a", "Mai", false, "AUDIO");

        assertEquals("Voice message", ConversationPreviewHelper.previewText(context, audio, "me"));
    }

    @Test
    public void typedMediaWithEmptyContentStillShowsLocalizedPreview() {
        Context context = mock(Context.class);
        when(context.getString(R.string.inbox_preview_photo)).thenReturn("Photo");
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        when(context.getString(R.string.inbox_preview_file)).thenReturn("File");

        ConversationSummary audio = conversation(
                "DIRECT", null, "", "Mai", false, "AUDIO");
        ConversationSummary image = conversation(
                "GROUP", "Team", null, "Mai", false, "IMAGE");
        ConversationSummary file = conversation(
                "DIRECT", null, "   ", null, false, "FILE");
        ConversationSummary text = conversation(
                "DIRECT", null, "", null, false, "TEXT");

        assertEquals("Voice message", ConversationPreviewHelper.previewText(context, audio, "me"));
        assertEquals("Mai: Photo", ConversationPreviewHelper.previewText(context, image, "me"));
        assertEquals("File", ConversationPreviewHelper.previewText(context, file, "me"));
        assertEquals("", ConversationPreviewHelper.previewText(context, text, "me"));
        assertEquals(InboxPreviewKind.VOICE, ConversationPreviewHelper.previewKind(audio));
    }

    @Test
    public void nullTypeStillFallsBackToContentMarkers() {
        Context context = mock(Context.class);
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        ConversationSummary legacy = conversation(
                "DIRECT", null, "VOICE|clip.m4a", null, false, null);

        assertEquals("Voice message", ConversationPreviewHelper.previewText(context, legacy, "me"));
        assertEquals(InboxPreviewKind.VOICE, ConversationPreviewHelper.previewKind(legacy));
    }

    @Test
    public void textTypeKeepsRawContentAndTextKind() {
        Context context = mock(Context.class);
        ConversationSummary text = conversation(
                "DIRECT", null, "plain words", null, false, "TEXT");

        assertEquals("plain words", ConversationPreviewHelper.previewText(context, text, "me"));
        assertEquals(InboxPreviewKind.TEXT, ConversationPreviewHelper.previewKind(text));
    }

    @Test
    public void nullLastMessageTypeKeepsLegacyRawBehavior() {
        Context context = mock(Context.class);
        ConversationSummary group = conversation(
                "GROUP", "Team", "An added Binh", "An", false, null);

        assertEquals("An: An added Binh",
                ConversationPreviewHelper.previewText(context, group, "me"));
    }

    @Test
    public void sharedLocationPreviewsAsTitleOrLabelNeverToken() {
        Context context = mock(Context.class);
        when(context.getString(R.string.shared_location_title)).thenReturn("Shared location");

        assertEquals("Shared location", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null,
                        "nexachat:loc:v1 21.0278,105.8342", null, false, "TEXT"), "me"));
        assertEquals("Home", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null,
                        "nexachat:loc:v1 21.0278,105.8342 Home", null, false, "TEXT"), "me"));
        assertEquals("Mai: Home", ConversationPreviewHelper.previewText(
                context, conversation("GROUP", "Team",
                        "nexachat:loc:v1 21.0278,105.8342 Home", "Mai", false, "TEXT"), "me"));
    }

    @Test
    public void sharedContactPreviewsAsNameNeverToken() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.shared_contact_preview), any()))
                .thenAnswer(invocation -> "Contact: "
                        + invocation.getArgument(1));

        assertEquals("Contact: An", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null,
                        "nexachat:contact:v1\nAn\n+84901234567", null, false, "TEXT"), "me"));
    }

    @Test
    public void composerDraftOverridesLastMessagePreview() {
        Context context = mock(Context.class);
        when(context.getString(eq(R.string.inbox_preview_draft), any()))
                .thenAnswer(invocation -> "Draft: " + invocation.getArgument(1));
        ConversationSummary conversation = conversation("DIRECT", null, "hello there", null, false);

        assertEquals("Draft: later", ConversationPreviewHelper.previewText(
                context, conversation, "me", "later"));
        assertEquals("hello there", ConversationPreviewHelper.previewText(
                context, conversation, "me", null));
    }

    @Test
    public void clipDraftCollapsesWhitespaceAndCapsLength() {
        assertEquals("hi there", ConversationPreviewHelper.clipDraft("  hi   there  "));
        assertEquals("a".repeat(80), ConversationPreviewHelper.clipDraft("a".repeat(90)));
    }

    @Test
    public void malformedSharedTokensStayRawText() {
        Context context = mock(Context.class);

        assertEquals("nexachat:loc:v1 91,0", ConversationPreviewHelper.previewText(
                context, conversation("DIRECT", null,
                        "nexachat:loc:v1 91,0", null, false, "TEXT"), "me"));
    }

    @Test
    public void captionlessTypedMediaStillShowsLocalizedLabelAndKind() {
        Context context = mock(Context.class);
        when(context.getString(R.string.inbox_preview_photo)).thenReturn("Photo");
        when(context.getString(R.string.inbox_preview_voice)).thenReturn("Voice message");
        when(context.getString(R.string.inbox_preview_file)).thenReturn("File");

        ConversationSummary directImageEmpty = conversation("DIRECT", null, "", "Binh", false, "IMAGE");
        ConversationSummary directVideoNull = conversation("DIRECT", null, null, "Binh", false, "VIDEO");
        ConversationSummary groupAudioEmpty = conversation("GROUP", "Team", "", "Mai", false, "AUDIO");
        ConversationSummary directFileNull = conversation("DIRECT", null, null, "Binh", false, "FILE");
        ConversationSummary blankText = conversation("DIRECT", null, "", "Binh", false, "TEXT");

        assertEquals("Photo", ConversationPreviewHelper.previewText(context, directImageEmpty, "me"));
        assertEquals("Photo", ConversationPreviewHelper.previewText(context, directVideoNull, "me"));
        assertEquals("Mai: Voice message", ConversationPreviewHelper.previewText(context, groupAudioEmpty, "me"));
        assertEquals("File", ConversationPreviewHelper.previewText(context, directFileNull, "me"));
        assertEquals("", ConversationPreviewHelper.previewText(context, blankText, "me"));
        assertEquals(InboxPreviewKind.PHOTO, ConversationPreviewHelper.previewKind(directImageEmpty));
        assertEquals(InboxPreviewKind.VOICE, ConversationPreviewHelper.previewKind(groupAudioEmpty));
        assertEquals(InboxPreviewKind.FILE, ConversationPreviewHelper.previewKind(directFileNull));
    }

    private static ConversationSummary conversation(
            String type, String title, String content, String sender, boolean deleted) {
        return conversation(type, title, content, sender, deleted, null);
    }

    private static ConversationSummary conversation(
            String type, String title, String content, String sender, boolean deleted,
            String lastMessageType) {
        return new ConversationSummary(
                "conversation", type, title, content, sender, null, 1L, 0, 0L,
                null, null, null, 0L, 0L, null, null, deleted, null,
                false, null, false, false, false, null,
                java.util.List.of(), false, false, lastMessageType);
    }

    private static ConversationSummary encryptedConversation(String content, String senderId) {
        return new ConversationSummary(
                "conversation", "DIRECT", null, content, null, null, 1L, 0, 0L,
                null, null, null, 0L, 0L, null, null, false, null,
                false, null, false, false, false, null,
                java.util.List.of(), false, true, "TEXT")
                .withLastMessageSenderId(senderId);
    }
}
