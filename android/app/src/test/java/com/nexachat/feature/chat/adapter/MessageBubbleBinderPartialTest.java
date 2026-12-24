package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import com.nexachat.R;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.ui.support.ReactionPicker;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.ReactionChip;
import com.nexachat.feature.chat.ui.MessageActionListener;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
/** Partial payload rebinds keep meta/content/accessibility correct without full content work. */
public final class MessageBubbleBinderPartialTest {

    private static final class Fixture {
        final Context context = mock(Context.class);
        final Resources resources = mock(Resources.class);
        final Resources.Theme theme = mock(Resources.Theme.class);
        final Configuration configuration = mock(Configuration.class);
        final DisplayMetrics metrics = mock(DisplayMetrics.class);
        final View root = mock(View.class);
        final View bubble = mock(View.class);
        final View meta = mock(View.class);
        final TextView body = mock(TextView.class);
        final TextView time = mock(TextView.class);
        final TextView edited = mock(TextView.class);
        final TextView deliveryText = mock(TextView.class);
        final ImageView deliveryIcon = mock(ImageView.class);
        final ImageView timerIcon = mock(ImageView.class);
        final ImageView starIcon = mock(ImageView.class);
        final ColorStateList colorStateList = mock(ColorStateList.class);
        final MessageBubbleBinder binder;
        final MessageRowViews views;

        Fixture(String bodyText) {
            this(bodyText, null);
        }

        Fixture(String bodyText, MessageActionListener actionListener) {
            configuration.uiMode = Configuration.UI_MODE_NIGHT_NO;
            configuration.densityDpi = 160;
            configuration.fontScale = 1f;
            metrics.density = 1f;
            when(context.getResources()).thenReturn(resources);
            when(context.getTheme()).thenReturn(theme);
            when(resources.getConfiguration()).thenReturn(configuration);
            when(resources.getDisplayMetrics()).thenReturn(metrics);
            when(resources.getDimension(anyInt())).thenReturn(8f);
            when(resources.getDimensionPixelSize(anyInt())).thenReturn(8);
            when(context.getString(anyInt())).thenAnswer(inv -> "s" + inv.getArgument(0));
            when(root.getContext()).thenReturn(context);
            when(root.getResources()).thenReturn(resources);
            when(root.findViewById(R.id.bubbleContainer)).thenReturn(bubble);
            when(root.findViewById(R.id.bubbleMeta)).thenReturn(meta);
            when(root.findViewById(R.id.messageBody)).thenReturn(body);
            when(bubble.getLayoutDirection()).thenReturn(View.LAYOUT_DIRECTION_LTR);
            when(body.getVisibility()).thenReturn(View.VISIBLE);
            when(body.getText()).thenReturn(bodyText);
            when(meta.findViewById(R.id.timeLabel)).thenReturn(time);
            when(meta.findViewById(R.id.editedLabel)).thenReturn(edited);
            when(meta.findViewById(R.id.deliveryIcon)).thenReturn(deliveryIcon);
            when(meta.findViewById(R.id.timerIcon)).thenReturn(timerIcon);
            when(meta.findViewById(R.id.starIcon)).thenReturn(starIcon);
            when(meta.findViewById(R.id.deliveryStatusText)).thenReturn(deliveryText);
            SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            binder = new MessageBubbleBinder(format, null, actionListener);
            views = MessageRowViews.of(root);
            when(root.getTag(R.id.tag_message_row_views)).thenReturn(views);
        }
    }

    private static void withAndroidStatics(ThrowingRunnable test) throws Exception {
        ColorStateList colorStateList = mock(ColorStateList.class);
        try (MockedConstruction<TypedValue> typedValues = mockConstruction(TypedValue.class);
             MockedConstruction<GradientDrawable> drawables = mockConstruction(GradientDrawable.class);
             MockedStatic<ContextCompat> compat = mockStatic(ContextCompat.class);
             MockedStatic<ColorStateList> csl = mockStatic(ColorStateList.class);
             MockedStatic<ViewCompat> viewCompat = mockStatic(ViewCompat.class);
             MockedStatic<Typeface> typefaces = mockStatic(Typeface.class)) {
            when(ContextCompat.getColor(any(Context.class), anyInt())).thenReturn(0xFF334455);
            when(ColorStateList.valueOf(anyInt())).thenReturn(colorStateList);
            test.run();
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    public void metaPayloadUpdatesOnlyMetaRowAndRefreshesAccessibilityDescription() throws Exception {
        withAndroidStatics(() -> {
            Fixture f = new Fixture("hello");
            ChatMessage message = message("m-1", "hello", DeliveryStatus.DELIVERED, null);
            MessageListItem item = MessageListItem.message(
                    message, MessageGroupPosition.SINGLE, false, false, true);
            f.binder.bindPartial(f.views, item, MessageRowPayload.META);

            verify(f.deliveryIcon).setVisibility(View.VISIBLE);
            verify(f.deliveryIcon).setImageResource(R.drawable.ic_check_double);
            verify(f.deliveryIcon).setContentDescription("s" + R.string.msg_delivered);
            verify(f.time).setText(any(CharSequence.class));
            verify(f.time).setTextColor(0xFF334455);
            verify(f.root).setContentDescription("hello");
            verify(f.body, never()).setText(anyInt());
            verify(f.body, never()).setText(any(CharSequence.class));
        });
    }

    @Test
    public void pinnedAndSeenMetaPayloadUpdatesStarAndDescriptionOnly() throws Exception {
        withAndroidStatics(() -> {
            Fixture f = new Fixture("hello");
            ChatMessage message = message("m-1", "hello", DeliveryStatus.SENT, null);
            MessageListItem item = MessageListItem.message(
                    message, MessageGroupPosition.SINGLE, false, false, false, false, true, false);
            f.binder.bindPartial(f.views, item, MessageRowPayload.META);

            verify(f.starIcon).setVisibility(View.VISIBLE);
            verify(f.starIcon).setImageTintList(any(ColorStateList.class));
            verify(f.root).setContentDescription("hello");
            verify(f.deliveryIcon).setVisibility(View.GONE);
            verify(f.body, never()).setText(any(CharSequence.class));
        });
    }

    @Test
    public void editedPayloadUpdatesBodyAndEditedLabelWithoutRebuildingMedia() throws Exception {
        withAndroidStatics(() -> {
            Fixture f = new Fixture("hello edited");
            ChatMessage message = message("m-1", "hello edited", DeliveryStatus.SENT, 2_000L);
            MessageListItem item = MessageListItem.message(
                    message, MessageGroupPosition.SINGLE, false, false, false);
            f.binder.bindPartial(f.views, item, MessageRowPayload.EDITED);

            verify(f.body).setText("hello edited");
            verify(f.body, atLeastOnce()).setContentDescription(null);
            verify(f.edited).setVisibility(View.VISIBLE);
            verify(f.edited).setText(R.string.message_edited);
            verify(f.root).setContentDescription("hello edited");
        });
    }

    @Test
    public void systemRowMetaPayloadKeepsPlainLabelWithNullDescription() throws Exception {
        withAndroidStatics(() -> {
            Fixture f = new Fixture("CALL|ENDED|12");
            ChatMessage message = new ChatMessage(
                    "m-sys", "c1", 1L, "u1", "User", "SYSTEM", "CALL|ENDED|12",
                    null, null, null, 1_000L, null, DeliveryStatus.SENT, false,
                    List.of(), List.of(), null, null, List.of(), false,
                    false, false, false, false, null, null);
            MessageListItem item = MessageListItem.message(
                    message, MessageGroupPosition.SINGLE, false, false, false);
            f.binder.bindPartial(f.views, item, MessageRowPayload.META);

            verify(f.root).setContentDescription(null);
            verify(f.meta).setVisibility(View.GONE);
        });
    }

    @Test
    public void cachedRowViewsReuseSingleLookupAcrossBindPasses() throws Exception {
        withAndroidStatics(() -> {
            Fixture f = new Fixture("hello");
            assertEquals(f.bubble, f.views.bubble);
            assertEquals(f.body, f.views.messageBody);
            assertEquals(f.meta, f.views.bubbleMeta);
            verify(f.root, org.mockito.Mockito.times(1)).findViewById(R.id.bubbleContainer);
            verify(f.root, org.mockito.Mockito.times(1)).findViewById(R.id.messageBody);
            verify(f.root, org.mockito.Mockito.times(1)).findViewById(R.id.bubbleMeta);
            // Simulate the RecyclerView holder contract: tag lookup returns the cached instance.
            when(f.root.getTag(R.id.tag_message_row_views)).thenReturn(f.views);
            org.junit.Assert.assertSame(f.views, MessageRowViews.of(f.root));
            verify(f.root, org.mockito.Mockito.times(1)).findViewById(R.id.bubbleContainer);
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    public void reactionsPartialRebindUpdatesPickerMineSelectionAndRemoveDescription() throws Exception {
        withAndroidStatics(() -> {
            MessageActionListener listener = mock(MessageActionListener.class);
            Fixture f = new Fixture("hello", listener);
            ChatMessage before = message("m-1", "hello", DeliveryStatus.SENT, null);
            ChatMessage after = new ChatMessage(
                    "m-1", "c1", 2L, "me-1", "Me", MessageDto.TYPE_TEXT, "hello",
                    null, null, null, 1_000L, "cm-1", DeliveryStatus.SENT, true,
                    List.of(), List.of(new ReactionChip("❤️", 1, true)), null, null);
            MessageListItem beforeItem = MessageListItem.message(
                    before, MessageGroupPosition.SINGLE, false, false, false);
            MessageListItem afterItem = MessageListItem.message(
                    after, MessageGroupPosition.SINGLE, false, false, false);
            assertEquals(MessageRowPayload.REACTIONS,
                    MessageRowPayload.classify(beforeItem, afterItem));

            List<Predicate<String>> predicates = new ArrayList<>();
            try (MockedStatic<ReactionPicker> pickers = mockStatic(ReactionPicker.class)) {
                ReactionPicker picker = mock(ReactionPicker.class);
                pickers.when(() -> ReactionPicker.bind(
                                any(View.class), any(Predicate.class), any(Consumer.class), any(Runnable.class)))
                        .thenAnswer(invocation -> {
                            predicates.add((Predicate<String>) invocation.getArgument(1));
                            return picker;
                        });

                // STATUS wires gestures on a readable row, registering the picker predicate.
                f.binder.bindPartial(f.views, beforeItem, MessageRowPayload.STATUS);
                assertEquals(1, predicates.size());
                Predicate<String> mine = predicates.get(0);
                assertFalse("no own reaction before the toggle", mine.test("❤️"));

                f.binder.bindPartial(f.views, afterItem, MessageRowPayload.REACTIONS);

                assertTrue("REACTIONS partial must update the picker's mine predicate",
                        mine.test("❤️"));
                assertFalse(mine.test("😂"));

                ChatMessage removed = message("m-1", "hello", DeliveryStatus.SENT, null);
                MessageListItem removedItem = MessageListItem.message(
                        removed, MessageGroupPosition.SINGLE, false, false, false);
                assertEquals(MessageRowPayload.REACTIONS,
                        MessageRowPayload.classify(afterItem, removedItem));
                f.binder.bindPartial(f.views, removedItem, MessageRowPayload.REACTIONS);
                assertFalse("removing the reaction clears the picker's mine predicate",
                        mine.test("❤️"));
            }
        });
    }

    @Test
    public void deletedPartialRestoresBubblePaddingAfterBorderlessStickerOrPhotoRow() throws Exception {
        withAndroidStatics(() -> {
            Fixture f = new Fixture("sticker");
            int[] padding = new int[4];
            doAnswer(invocation -> {
                padding[0] = invocation.getArgument(0);
                padding[1] = invocation.getArgument(1);
                padding[2] = invocation.getArgument(2);
                padding[3] = invocation.getArgument(3);
                return null;
            }).when(f.bubble).setPadding(anyInt(), anyInt(), anyInt(), anyInt());
            f.bubble.setPadding(0, 0, 0, 0);

            ChatMessage before = message("m-1", "sticker-token", DeliveryStatus.SENT, null);
            ChatMessage tombstone = new ChatMessage(
                    "m-1", "c1", 2L, "me-1", "Me", MessageDto.TYPE_TEXT, "",
                    null, null, null, 1_000L, "cm-1", DeliveryStatus.SENT, true,
                    List.of(), List.of(), null, 2_000L);
            MessageListItem oldItem = MessageListItem.message(
                    before, MessageGroupPosition.SINGLE, false, false, false);
            MessageListItem newItem = MessageListItem.message(
                    tombstone, MessageGroupPosition.SINGLE, false, false, false);
            assertEquals("borderless sticker/photo tombstone still uses the DELETED partial",
                    MessageRowPayload.DELETED, MessageRowPayload.classify(oldItem, newItem));

            f.binder.bindPartial(f.views, newItem, MessageRowPayload.DELETED);

            assertEquals(8, padding[0]);
            assertEquals(8, padding[1]);
            assertEquals(8, padding[2]);
            assertEquals(8, padding[3]);
            verify(f.bubble).setBackground(any(Drawable.class));
            verify(f.root).setMinimumHeight(8);
            verify(f.body).setText(R.string.message_deleted);
            verify(f.body).setVisibility(View.VISIBLE);
        });
    }

    private static ChatMessage message(String id, String content, DeliveryStatus status, Long editedAt) {
        return new ChatMessage(id, "c1", 2L, "me-1", "Me", MessageDto.TYPE_TEXT, content,
                null, null, null, 1_000L, "cm-1", status, true,
                List.of(), List.of(), editedAt, null);
    }
}
