package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.nexachat.MainActivity;
import com.nexachat.R;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.viewmodel.TranslationUiState;
import com.nexachat.feature.chat.ui.MessageActionListener;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
@RunWith(AndroidJUnit4.class)
public final class ChatAndInboxLayoutInstrumentedTest {
    @Test
    public void rowDividerClearsTallContentInBothLanguagesAndThemes() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Locale locale : new Locale[] {Locale.US, Locale.forLanguageTag("vi-VN")}) {
                for (boolean night : new boolean[] {false, true}) {
                    Context context = themedContext(locale, night, 2f);
                    ConstraintLayout row = (ConstraintLayout) inflate(context, R.layout.item_inbox_conversation);
                    TextView preview = row.findViewById(R.id.preview);
                    preview.setText("NexaChat");
                    ChipGroup labels = row.findViewById(R.id.labelChips);
                    for (int number = 1; number <= 5; number++) {
                        Chip chip = new Chip(context);
                        chip.setText(context.getString(R.string.settings_language) + " " + number);
                        labels.addView(chip);
                    }
                    labels.setVisibility(View.VISIBLE);
                    layout(row, 320);
                    View divider = row.getChildAt(row.getChildCount() - 1);
                    int bottomGap = context.getResources().getDimensionPixelSize(R.dimen.space_sm);
                    assertTrue("Fixture must wrap labels",
                            labels.getChildAt(0).getTop() < labels.getChildAt(labels.getChildCount() - 1).getTop());
                    assertTrue("Divider overlaps labels or lacks the required gap for " + locale + "/" + night,
                            divider.getTop() >= labels.getBottom() + bottomGap);
                    assertEquals("Divider must sit at the row edge", row.getHeight(), divider.getBottom());
                }
            }
        });
    }

    @Test
    public void unmeasuredChatRowsRetainTheirXmlWidthLimits() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext(Locale.US, false, 1f);
            View row = inflate(context, R.layout.item_message_text_outgoing);
            float initialStart = guidePercent(row, R.id.bubbleStartLimit);
            float initialEnd = guidePercent(row, R.id.bubbleEndLimit);
            new MessageBubbleLayoutBinder().bind(row);
            assertEquals(initialStart, guidePercent(row, R.id.bubbleStartLimit), 0f);
            assertEquals(initialEnd, guidePercent(row, R.id.bubbleEndLimit), 0f);
        });
    }

    @Test
    public void textRowsCreateTranslationViewsOnDemandAndResetWhenRecycled() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int layout : new int[] {R.layout.item_message_text_incoming, R.layout.item_message_text_outgoing}) {
                Context context = themedContext(Locale.forLanguageTag("vi-VN"), true, 2f);
                View row = inflate(context, layout);
                MessageBubbleBinder binder = new MessageBubbleBinder(
                        new SimpleDateFormat("HH:mm", Locale.US), null, null);
                MessageListItem first = textRow("first", layout == R.layout.item_message_text_outgoing);
                MessageListItem second = textRow("second", layout == R.layout.item_message_text_outgoing);
                binder.bindMessageRow(row, first);
                assertNull("An untranslated row should not create the translation views", row.findViewById(R.id.translationBlock));

                binder.setTranslations(Map.of("first", TranslationUiState.loading("vi")));
                binder.bindMessageRow(row, first);
                View block = row.findViewById(R.id.translationBlock);
                assertNotNull(block);
                assertEquals(View.VISIBLE, block.getVisibility());
                assertEquals(View.VISIBLE, block.findViewById(R.id.translationProgress).getVisibility());

                binder.setTranslations(Map.of("first", TranslationUiState.ready("Xin chào", "en", "vi")));
                binder.bindMessageRow(row, first);
                assertSame(block, row.findViewById(R.id.translationBlock));
                TextView translation = block.findViewById(R.id.translationText);
                assertEquals(View.VISIBLE, translation.getVisibility());
                assertEquals("Xin chào", translation.getText().toString());

                binder.bindMessageRow(row, second);
                assertEquals(View.GONE, block.getVisibility());

                AtomicReference<String> retried = new AtomicReference<>();
                binder.setTranslationRetry(id -> {
                    retried.set(id);
                    return true;
                });
                binder.setTranslations(Map.of("second", TranslationUiState.error("vi", "AI_CONSENT_REQUIRED")));
                binder.bindMessageRow(row, second);
                View error = block.findViewById(R.id.translationErrorRow);
                View retry = block.findViewById(R.id.translationRetry);
                TextView errorMessage = block.findViewById(R.id.translationErrorText);
                assertEquals(View.VISIBLE, error.getVisibility());
                assertTrue(errorMessage.getText().toString().contains(
                        context.getString(R.string.settings_ai_summary_consent_title)));
                assertEquals(View.GONE, retry.getVisibility());
                assertFalse(error.isClickable());
                assertFalse(error.isFocusable());
                assertFalse(error.performClick());
                assertNull(retried.get());

                binder.setTranslations(Map.of("second", TranslationUiState.error("vi", "TIMEOUT")));
                binder.bindMessageRow(row, second);
                assertSame(block, row.findViewById(R.id.translationBlock));
                assertEquals(View.VISIBLE, block.getVisibility());
                assertEquals(View.GONE, translation.getVisibility());
                assertEquals(View.VISIBLE, error.getVisibility());
                assertEquals(View.VISIBLE, retry.getVisibility());
                assertTrue(error.isClickable());
                assertTrue(error.isFocusable());
                assertTrue(error.performClick());
                assertEquals("second", retried.get());
            }
        });
    }

    private static MessageListItem textRow(String id, boolean mine) {
        return textRow(id, mine, "Source text");
    }

    private static MessageListItem textRow(String id, boolean mine, String content) {
        ChatMessage message = new ChatMessage(id, "conversation", null, "sender", "QA Sender", "TEXT",
                content, null, null, null, 1_000L, null, DeliveryStatus.SENT, mine, List.of(), List.of(), null, null);
        return MessageListItem.message(message, MessageGroupPosition.SINGLE, false, false, false, false);
    }

    @Test
    public void plainTextRowsDoNotInflateSharedCards() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext(Locale.forLanguageTag("vi-VN"), true, 2f);
            for (int layout : new int[] {R.layout.item_message_text_incoming, R.layout.item_message_text_outgoing}) {
                boolean mine = layout == R.layout.item_message_text_outgoing;
                View row = inflate(context, layout);
                MessageBubbleBinder binder = new MessageBubbleBinder(
                        new SimpleDateFormat("HH:mm", Locale.US), null, null);
                binder.bindMessageRow(row, textRow("plain", mine));
                assertNull("Plain text inflated the shared location card", row.findViewById(R.id.sharedLocationCard));
                assertNull("Plain text inflated the shared contact card", row.findViewById(R.id.sharedContactCard));

                binder.bindMessageRow(row, textRow("map", mine, SharedContent.encodeLocation(0, 0, "QA map")));
                assertNotNull(row.findViewById(R.id.sharedLocationCard));
                assertNull("A map should not inflate a contact card", row.findViewById(R.id.sharedContactCard));
            }
        });
    }

    @Test
    public void recycledTextRowsBindSharedCardContentAndActions() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = themedContext(Locale.forLanguageTag("vi-VN"), true, 2f);
            for (int layout : new int[] {R.layout.item_message_text_incoming, R.layout.item_message_text_outgoing}) {
                boolean mine = layout == R.layout.item_message_text_outgoing;
                View row = inflate(context, layout);
                RecordingSharedCardActions actions = new RecordingSharedCardActions();
                MessageBubbleBinder binder = new MessageBubbleBinder(
                        new SimpleDateFormat("HH:mm", Locale.US), null, actions);
                int cardWidth = context.getResources().getDimensionPixelSize(R.dimen.shared_card_width);

                SharedContent.Location map = new SharedContent.Location(10.25, 106.5, "QA map");
                binder.bindMessageRow(row, textRow("location", mine, SharedContent.encode(map)));
                View locationCard = row.findViewById(R.id.sharedLocationCard);
                assertEquals(View.VISIBLE, locationCard.getVisibility());
                assertEquals(cardWidth, locationCard.getLayoutParams().width);
                assertEquals("QA map", ((TextView) locationCard.findViewById(R.id.sharedLocationTitle))
                        .getText().toString());
                assertEquals(View.GONE, row.findViewById(R.id.messageBody).getVisibility());
                assertTrue(locationCard.findViewById(R.id.sharedLocationOpen).performClick());
                assertEquals(map, actions.map);

                SharedContent.Contact first = new SharedContent.Contact("QA first", "+12025550123");
                binder.bindMessageRow(row, textRow("contact", mine, SharedContent.encode(first)));
                View contactCard = row.findViewById(R.id.sharedContactCard);
                assertEquals(View.GONE, locationCard.getVisibility());
                assertEquals(View.VISIBLE, contactCard.getVisibility());
                assertEquals(cardWidth, contactCard.getLayoutParams().width);
                assertTrue(contactCard.findViewById(R.id.sharedContactMessage).performClick());
                assertEquals(first, actions.message);

                binder.bindMessageRow(row, textRow("plain", mine));
                assertEquals(View.GONE, locationCard.getVisibility());
                assertEquals(View.GONE, contactCard.getVisibility());
                TextView body = row.findViewById(R.id.messageBody);
                assertEquals(View.VISIBLE, body.getVisibility());
                assertEquals("Source text", body.getText().toString());

                SharedContent.Contact next = new SharedContent.Contact("QA next", "+12025550124");
                binder.bindMessageRow(row, textRow("next", mine, SharedContent.encode(next)));
                assertSame(contactCard, row.findViewById(R.id.sharedContactCard));
                assertEquals(View.VISIBLE, contactCard.getVisibility());
                assertEquals("QA next", ((TextView) contactCard.findViewById(R.id.sharedContactName))
                        .getText().toString());
                assertTrue(contactCard.findViewById(R.id.sharedContactMessage).performClick());
                assertTrue(contactCard.findViewById(R.id.sharedContactAdd).performClick());
                assertEquals(next, actions.message);
                assertEquals(next, actions.added);
            }
        });
    }

    @Test
    public void longPressReactionsFollowTheReboundMessageAndKeepMoreActions() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var actions = new RecordingSharedCardActions();
        AtomicReference<View> message = new AtomicReference<>();
        var binder = new MessageBubbleBinder(new SimpleDateFormat("HH:mm", Locale.US), null, actions);
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View row = LayoutInflater.from(activity).inflate(
                        R.layout.item_message_text_incoming, new FrameLayout(activity), false);
                activity.addContentView(row, new FrameLayout.LayoutParams(
                        -1, -2, android.view.Gravity.CENTER_VERTICAL));
                binder.bindMessageRow(row, textRow("original", false));
                message.set(row);
            });
            instrumentation.waitForIdleSync();
            scenario.onActivity(activity -> assertTrue(message.get().performLongClick()));
            assertNotNull(awaitOption("❤️", true));
            assertNull(actions.reacted.get());
            assertNull(actions.more.get());

            scenario.onActivity(activity -> binder.bindMessageRow(message.get(), textRow("next", false)));
            assertNull("Stale popup after recycling", awaitOption("❤️", false));
            scenario.onActivity(activity -> assertTrue(message.get().performLongClick()));
            var heart = awaitOption("❤️", true);
            assertNotNull(heart);
            assertTrue(heart.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            instrumentation.waitForIdleSync();
            assertEquals("next:❤️", actions.reacted.get());
            assertNull(actions.more.get());

            scenario.onActivity(activity -> assertTrue(message.get().performLongClick()));
            var more = awaitOption(message.get().getContext().getString(R.string.message_actions_title), true);
            assertNotNull(more);
            assertTrue(more.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            instrumentation.waitForIdleSync();
            assertEquals("next", actions.more.get());
        }
    }

    private static AccessibilityNodeInfo awaitOption(String text, boolean visible) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long end = SystemClock.uptimeMillis() + 3500;
        AccessibilityNodeInfo option;
        do {
            var window = automation.getRootInActiveWindow();
            option = window == null ? null : window.findAccessibilityNodeInfosByText(text).stream()
                    .filter(node -> node.isVisibleToUser() && node.isClickable() && text.contentEquals(String.valueOf(node.getText())))
                    .findFirst().orElse(null);
            if (window != null && (option != null) == visible) return option;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < end);
        return option;
    }

    private static final class RecordingSharedCardActions implements MessageActionListener {
        private final AtomicReference<String> reacted = new AtomicReference<>();
        private final AtomicReference<String> more = new AtomicReference<>();
        private SharedContent.Location map;
        private SharedContent.Contact message;
        private SharedContent.Contact added;

        @Override public void onMessageTap(@NonNull String messageId) {}
        @Override public void onMessageLongPress(@NonNull String messageId) { more.set(messageId); }
        @Override public void onRetryTap(@NonNull String messageId) {}
        @Override public void onReplyQuoteTap(@NonNull String replyToId) {}
        @Override public void onOpenMedia(@NonNull String messageId, @NonNull AttachmentDto attachment) {}
        @Override public void onOpenFile(@NonNull String messageId, @NonNull AttachmentDto attachment) {}
        @Override public void onReactionTap(@NonNull String messageId, @NonNull String emoji) { reacted.set(messageId + ":" + emoji); }
        @Override public void onOpenMap(@NonNull SharedContent.Location location, boolean encrypted) { map = location; }
        @Override public void onMessageContact(@NonNull SharedContent.Contact contact) { message = contact; }
        @Override public void onAddContact(@NonNull SharedContent.Contact contact) { added = contact; }
    }

    private static Context themedContext(Locale locale, boolean night, float fontScale) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocales(new LocaleList(locale));
        config.fontScale = fontScale;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return new ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_NexaChat_Views);
    }

    private static View inflate(Context context, int layout) {
        return LayoutInflater.from(context).inflate(layout, new FrameLayout(context), false);
    }

    private static void layout(View view, int widthPx) {
        view.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, widthPx, view.getMeasuredHeight());
    }

    private static float guidePercent(View row, int id) {
        return ((ConstraintLayout.LayoutParams) row.findViewById(id).getLayoutParams()).guidePercent;
    }
}
