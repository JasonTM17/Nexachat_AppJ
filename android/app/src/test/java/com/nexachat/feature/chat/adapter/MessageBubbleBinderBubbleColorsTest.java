package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import com.nexachat.R;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.ui.support.ReactionPicker;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.feature.chat.model.ChatBubbleColors;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
/**
 * Regression coverage for the transparent-bubble bug: the bubble fill must be resolved from
 * message + theme state before the shape is painted instead of being read back from the view's
 * previous tint (which is null on fresh rows and stale on recycled ones).
 */
public final class MessageBubbleBinderBubbleColorsTest {

    private static final int COLOR_BUBBLE_OTHER = 0xFFF3ECF0;
    private static final int COLOR_BUBBLE_OTHER_NIGHT = 0xFF2F2B30;
    private static final int COLOR_ERROR_CONTAINER = 0xFFF9DEDC;
    private static final int COLOR_TERTIARY_CONTAINER = 0xFFEADDFF;
    private static final int COLOR_SYSTEM = 0xFFE7E0EC;
    private static final int COLOR_TOMBSTONE = 0xFFF7F2FA;
    private static final int COLOR_OUTLINE = 0xFF79747E;
    private static final int COLOR_MENTION = 0xFFE8DEF8;
    private static final int STALE_TINT_COLOR = 0xFF00FF00;

    private static final class StaticEnv implements AutoCloseable {
        final MockedConstruction<TypedValue> typedValues;
        final MockedConstruction<GradientDrawable> drawables;
        final MockedConstruction<SpannableString> spannables;
        final MockedStatic<ContextCompat> compat;
        final MockedStatic<ColorStateList> colorStateLists;
        final MockedStatic<ViewCompat> viewCompat;
        final MockedStatic<Typeface> typefaces;
        final MockedStatic<ReactionPicker> reactionPickers;
        final Map<Integer, Integer> resourceColors = new HashMap<>();
        final Map<Integer, ColorStateList> listsByColor = new HashMap<>();
        final List<Integer> resolvedTints = new ArrayList<>();
        final Deque<ColorStateList> prebuiltLists = new ArrayDeque<>();

        StaticEnv(boolean night) {
            // Pre-build every ColorStateList mock before the static mock is installed.
            for (int i = 0; i < 32; i++) {
                prebuiltLists.add(mock(ColorStateList.class));
            }
            resourceColors.put(R.color.bubble_other,
                    night ? COLOR_BUBBLE_OTHER_NIGHT : COLOR_BUBBLE_OTHER);
            resourceColors.put(R.color.colorErrorContainer, COLOR_ERROR_CONTAINER);
            resourceColors.put(R.color.chat_bubble_outgoing_text,
                    night ? 0xFFF6DFF0 : 0xFFFFFCFF);
            resourceColors.put(R.color.chat_bubble_read_tick,
                    night ? 0xFF8CD6B7 : 0xFFC5EEDC);
            resourceColors.put(R.color.colorPrimary, 0xFF6750A4);
            resourceColors.put(R.color.colorError, 0xFFB3261E);
            typedValues = mockConstruction(TypedValue.class);
            drawables = mockConstruction(GradientDrawable.class);
            spannables = mockConstruction(SpannableString.class);
            compat = mockStatic(ContextCompat.class);
            colorStateLists = mockStatic(ColorStateList.class);
            viewCompat = mockStatic(ViewCompat.class);
            typefaces = mockStatic(Typeface.class);
            reactionPickers = mockStatic(ReactionPicker.class);
            when(ContextCompat.getColor(any(Context.class), anyInt())).thenAnswer(inv -> {
                int resId = inv.getArgument(1);
                Integer color = resourceColors.get(resId);
                return color != null ? color : 0xFF334455;
            });
            when(ColorStateList.valueOf(anyInt())).thenAnswer(inv -> {
                int color = inv.getArgument(0);
                resolvedTints.add(color);
                return listFor(color);
            });
        }

        ColorStateList listFor(int color) {
            ColorStateList existing = listsByColor.get(color);
            if (existing != null) {
                return existing;
            }
            ColorStateList created = prebuiltLists.removeFirst();
            when(created.getDefaultColor()).thenReturn(color);
            listsByColor.put(color, created);
            return created;
        }

        int lastResolvedColor() {
            return resolvedTints.get(resolvedTints.size() - 1);
        }

        @Override
        public void close() {
            reactionPickers.close();
            typefaces.close();
            viewCompat.close();
            colorStateLists.close();
            compat.close();
            spannables.close();
            drawables.close();
            typedValues.close();
        }
    }

    private static final class RowFixture {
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
        final MessageBubbleBinder binder;
        final MessageRowViews views;
        String bodyText = "hello";
        boolean night;

        RowFixture(boolean night) {
            this.night = night;
            configuration.uiMode = night
                    ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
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
            when(bubble.getBackground()).thenReturn(mock(Drawable.class));
            when(bubble.getLayoutDirection()).thenReturn(View.LAYOUT_DIRECTION_LTR);
            when(body.getVisibility()).thenReturn(View.VISIBLE);
            when(body.getText()).thenAnswer(inv -> bodyText);
            when(meta.findViewById(R.id.timeLabel)).thenReturn(time);
            when(meta.findViewById(R.id.editedLabel)).thenReturn(edited);
            when(meta.findViewById(R.id.deliveryIcon)).thenReturn(deliveryIcon);
            when(meta.findViewById(R.id.timerIcon)).thenReturn(timerIcon);
            when(meta.findViewById(R.id.starIcon)).thenReturn(starIcon);
            when(meta.findViewById(R.id.deliveryStatusText)).thenReturn(deliveryText);
            SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            binder = new MessageBubbleBinder(format, null, null);
            views = MessageRowViews.of(root);
            when(root.getTag(R.id.tag_message_row_views)).thenReturn(views);
        }

        GradientDrawable shape() {
            return (GradientDrawable) views.bubbleShape();
        }
    }

    private static void stubThemeColor(Resources.Theme theme, int attr, int argb) {
        when(theme.resolveAttribute(eq(attr), any(TypedValue.class), eq(true))).thenAnswer(inv -> {
            TypedValue value = inv.getArgument(1);
            value.resourceId = 0;
            value.data = argb;
            return true;
        });
    }

    private static void stubThemeColors(Resources.Theme theme) {
        stubThemeColor(theme, com.google.android.material.R.attr.colorTertiaryContainer,
                COLOR_TERTIARY_CONTAINER);
        stubThemeColor(theme, com.google.android.material.R.attr.colorSurfaceVariant, COLOR_SYSTEM);
        stubThemeColor(theme, com.google.android.material.R.attr.colorSurfaceContainerLow,
                COLOR_TOMBSTONE);
        stubThemeColor(theme, com.google.android.material.R.attr.colorOutlineVariant, COLOR_OUTLINE);
        stubThemeColor(theme, com.google.android.material.R.attr.colorSecondaryContainer,
                COLOR_MENTION);
        stubThemeColor(theme, com.google.android.material.R.attr.colorOnSurface, 0xFF29232B);
        stubThemeColor(theme, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF49454F);
        stubThemeColor(theme, com.google.android.material.R.attr.colorOnTertiaryContainer, 0xFF21005D);
        stubThemeColor(theme, com.google.android.material.R.attr.colorOnSecondaryContainer,
                0xFF1D192B);
        stubThemeColor(theme, com.google.android.material.R.attr.colorOnErrorContainer, 0xFF410002);
        stubThemeColor(theme, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4);
        stubThemeColor(theme, androidx.appcompat.R.attr.colorError, 0xFFB3261E);
    }

    // --- Pure resolver: theme, scheme, role and chat color -------------------------------

    @Test
    public void resolveFillColorFollowsSchemeRoleAndSelectedChatColor() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            ChatMessage own = message("m-own", "hello", true, DeliveryStatus.SENT);
            ChatMessage peer = message("m-peer", "hi", false, DeliveryStatus.SENT);
            ChatMessage failed = message("m-fail", "oops", true, DeliveryStatus.FAILED);

            int ownLight = f.binder.resolveBubbleFillColor(f.context, own, false);
            assertEquals(ChatColor.DEFAULT.getDayArgb(), ownLight);
            assertEquals(0xFF, (ownLight >>> 24) & 0xFF);
            assertNotEquals("own bubble must not fall back to transparent", 0x00000000, ownLight);
            assertEquals(COLOR_BUBBLE_OTHER,
                    f.binder.resolveBubbleFillColor(f.context, peer, false));
            assertEquals(COLOR_ERROR_CONTAINER,
                    f.binder.resolveBubbleFillColor(f.context, failed, false));
            assertEquals(COLOR_TERTIARY_CONTAINER,
                    f.binder.resolveBubbleFillColor(f.context, own, true));
            assertEquals(COLOR_SYSTEM,
                    f.binder.resolveBubbleFillColor(f.context, systemMessage(), false));
            assertEquals(COLOR_TOMBSTONE,
                    f.binder.resolveBubbleFillColor(f.context, tombstoneMessage(), false));

            f.binder.setChatColor(ChatColor.TEAL);
            assertEquals(ChatColor.TEAL.getDayArgb(),
                    f.binder.resolveBubbleFillColor(f.context, own, false));

            // Same context/resources bucket switches to night mode: cache must invalidate
            // and the outgoing bubble must use the night palette.
            f.configuration.uiMode = Configuration.UI_MODE_NIGHT_YES;
            env.resourceColors.put(R.color.bubble_other, COLOR_BUBBLE_OTHER_NIGHT);
            assertEquals(ChatColor.TEAL.getNightArgb(),
                    f.binder.resolveBubbleFillColor(f.context, own, false));
            assertEquals(COLOR_BUBBLE_OTHER_NIGHT,
                    f.binder.resolveBubbleFillColor(f.context, peer, false));
            assertEquals("resolving fill must not create or read a tint list",
                    0, env.resolvedTints.size());
        }
    }

    @Test
    public void bubbleTextContrastMeetsContractForEveryChatColorAndScheme() throws Exception {
        for (String theme : new String[] {"values", "values-night"}) {
            boolean night = theme.endsWith("-night");
            Map<String, String> colors = new HashMap<>();
            colors.putAll(readColors(new File("src/main/res/" + theme + "/colors_nexachat.xml")));
            colors.putAll(readColors(new File("src/main/res/" + theme + "/chat_bubble_colors.xml")));
            int outgoingText = parseColor(resolveColor("chat_bubble_outgoing_text", colors));
            int incomingText = parseColor(resolveColor("colorOnSurface", colors));
            int incomingBubble = parseColor(resolveColor("bubble_other", colors));
            assertTrue(theme + " incoming text contrast="
                            + MessageBubbleBinder.contrastRatio(incomingText, incomingBubble),
                    MessageBubbleBinder.contrastRatio(incomingText, incomingBubble) >= 4.5d);
            for (ChatColor color : ChatColor.values()) {
                int fill = color.bubbleArgb(night);
                double ratio = MessageBubbleBinder.contrastRatio(outgoingText, fill);
                assertTrue(theme + " " + color.name() + " outgoing text contrast=" + ratio,
                        ratio >= 4.5d);
            }
        }
    }

    // --- Binder sequencing: fresh, recycled and partial rows ------------------------------

    @Test
    public void freshRowPaintsResolvedGradientBeforeBackgroundAndClearsTint() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            ChatMessage own = message("m-own", "hello", true, DeliveryStatus.SENT);
            MessageListItem item = item(own);
            // Fresh recycled-view holder: no previous tint exists.
            when(f.bubble.getBackgroundTintList()).thenReturn(null);

            f.binder.bindPartial(f.views, item, MessageRowPayload.STATUS);

            int[] expectedGradient = ChatBubbleColors.bubbleGradientArgb(ChatColor.DEFAULT, false);
            GradientDrawable drawable = f.shape();
            verify(drawable).setColors(aryEq(expectedGradient));
            verify(drawable).setOrientation(GradientDrawable.Orientation.TL_BR);
            verify(drawable).setStroke(0, 0);
            verify(drawable, never()).setColor(anyInt());
            verify(f.bubble, never()).getBackgroundTintList();
            verify(f.bubble).setBackgroundTintList(isNull());
            verify(f.bubble, never()).setBackgroundTintList(any(ColorStateList.class));
            assertFalse("a gradient bubble must never be flattened by a transparent tint",
                    env.resolvedTints.contains(0));
            assertFalse(env.resolvedTints.contains(expectedGradient[0]));
            assertFalse(env.resolvedTints.contains(expectedGradient[1]));
            InOrder order = inOrder(drawable, f.bubble);
            order.verify(drawable).setColors(aryEq(expectedGradient));
            order.verify(f.bubble).setBackground(drawable);
            order.verify(f.bubble).setBackgroundTintList(isNull());
        }
    }

    @Test
    public void recycledRowIgnoresStaleTintAndUsesNewGradient() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        ColorStateList staleTint = mock(ColorStateList.class);
        when(staleTint.getDefaultColor()).thenReturn(STALE_TINT_COLOR);
        try (StaticEnv env = new StaticEnv(false)) {
            ChatMessage own = message("m-own", "hello", true, DeliveryStatus.SENT);
            f.binder.setChatColor(ChatColor.BLUE);
            // Recycled holder still carries the previous row's tint.
            when(f.bubble.getBackgroundTintList()).thenReturn(staleTint);

            f.binder.bindPartial(f.views, item(own), MessageRowPayload.STATUS);

            int[] expectedGradient = ChatBubbleColors.bubbleGradientArgb(ChatColor.BLUE, false);
            assertNotEquals(STALE_TINT_COLOR, expectedGradient[0]);
            GradientDrawable drawable = f.shape();
            verify(drawable).setColors(aryEq(expectedGradient));
            verify(drawable).setOrientation(GradientDrawable.Orientation.TL_BR);
            verify(drawable, never()).setColor(anyInt());
            verify(f.bubble, never()).getBackgroundTintList();
            verify(f.bubble).setBackgroundTintList(isNull());
            InOrder order = inOrder(drawable, f.bubble);
            order.verify(drawable).setColors(aryEq(expectedGradient));
            order.verify(f.bubble).setBackground(drawable);
            order.verify(f.bubble).setBackgroundTintList(isNull());
        }
    }

    @Test
    public void peerAndFailedRowsResolveIncomingAndErrorFillsInBothSchemes() {
        for (boolean night : new boolean[] {false, true}) {
            RowFixture f = new RowFixture(night);
            stubThemeColors(f.theme);
            try (StaticEnv env = new StaticEnv(night)) {
                ChatMessage peer = message("m-peer", "hi", false, DeliveryStatus.SENT);
                f.binder.bindPartial(f.views, item(peer), MessageRowPayload.STATUS);
                int peerFill = night ? COLOR_BUBBLE_OTHER_NIGHT : COLOR_BUBBLE_OTHER;
                assertEquals(0xFF, (peerFill >>> 24) & 0xFF);
                verify(f.shape()).setColor(peerFill);
                verify(f.shape()).setStroke(8, COLOR_OUTLINE);
                verify(f.bubble).setBackgroundTintList(env.listFor(peerFill));
                clearInvocations(f.bubble, f.shape());

                ChatMessage own = message("m-own", "hello", true, DeliveryStatus.SENT);
                f.binder.bindPartial(f.views, item(own), MessageRowPayload.STATUS);
                int[] ownGradient = ChatBubbleColors.bubbleGradientArgb(ChatColor.DEFAULT, night);
                verify(f.shape()).setColors(aryEq(ownGradient));
                verify(f.shape(), never()).setColor(anyInt());
                verify(f.bubble).setBackgroundTintList(isNull());
                clearInvocations(f.bubble, f.shape());

                ChatMessage failed = message("m-fail", "oops", true, DeliveryStatus.FAILED);
                f.binder.bindPartial(f.views, item(failed), MessageRowPayload.STATUS);
                verify(f.shape()).setColor(COLOR_ERROR_CONTAINER);
                verify(f.shape()).setStroke(8, 0xFFB3261E);
                verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_ERROR_CONTAINER));
            }
        }
    }

    @Test
    public void colorsPartialResolvesNewChatColorAndKeepsMentionHighlight() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            f.binder.setCurrentUserId("me-1");
            ChatMessage own = message("m-own", "hello", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(own), MessageRowPayload.STATUS);
            clearInvocations(f.bubble, f.shape());

            f.binder.setChatColor(ChatColor.TEAL);
            f.binder.bindPartial(f.views, item(own), MessageRowPayload.COLORS);
            int[] tealGradient = ChatBubbleColors.bubbleGradientArgb(ChatColor.TEAL, false);
            verify(f.shape()).setColors(aryEq(tealGradient));
            verify(f.shape(), never()).setColor(anyInt());
            verify(f.bubble).setBackgroundTintList(isNull());
            verify(f.bubble, never()).setBackgroundTintList(any(ColorStateList.class));
            assertFalse("gradient colors partial never builds a tint list from the gradient stops",
                    env.resolvedTints.contains(tealGradient[0])
                            || env.resolvedTints.contains(tealGradient[1]));
            clearInvocations(f.bubble, f.shape());

            ChatMessage mentioned = new ChatMessage(
                    "m-mention", "c1", 2L, "peer-1", "Peer", MessageDto.TYPE_TEXT, "@me hi",
                    null, null, null, 1_000L, "cm-1", DeliveryStatus.SENT, false,
                    List.of(), List.of(), null, null,
                    List.of(new MessageMention("me-1", 0, 3)), false);
            f.bodyText = "@me hi";
            f.binder.bindPartial(f.views, item(mentioned), MessageRowPayload.MENTIONS);
            assertEquals(COLOR_MENTION, env.lastResolvedColor());
            verify(f.bubble, org.mockito.Mockito.atLeastOnce())
                    .setBackgroundTintList(env.listFor(COLOR_MENTION));

            // Clearing the mention view recomputes the normal fill tint from theme state.
            f.binder.setCurrentUserId("someone-else");
            f.binder.bindPartial(f.views, item(mentioned), MessageRowPayload.MENTIONS);
            int peerFill = COLOR_BUBBLE_OTHER;
            assertEquals(peerFill, env.lastResolvedColor());
            verify(f.bubble, org.mockito.Mockito.atLeastOnce())
                    .setBackgroundTintList(env.listFor(peerFill));
            assertTrue("peer fill stays painted on the shape too", org.mockito.Mockito.mockingDetails(f.shape()).getInvocations().stream()
                    .filter(i -> i.getMethod().getName().equals("setColor")
                            && Integer.valueOf(peerFill).equals(i.getArgument(0)))
                    .count() >= 1);
        }
    }

    @Test
    public void editedPartialReappliesCurrentGradient() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            ChatMessage original = message("m-1", "hello", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(original), MessageRowPayload.STATUS);
            clearInvocations(f.bubble, f.shape());
            f.bodyText = "hello edited";

            ChatMessage edited = message("m-1", "hello edited", true, DeliveryStatus.SENT, 2_000L);
            f.binder.bindPartial(f.views, item(edited), MessageRowPayload.EDITED);

            verify(f.body).setText("hello edited");
            verify(f.shape()).setColors(aryEq(
                    ChatBubbleColors.bubbleGradientArgb(ChatColor.DEFAULT, false)));
            verify(f.bubble).setBackground(f.shape());
            verify(f.bubble).setBackgroundTintList(isNull());
            verify(f.shape(), never()).setColor(anyInt());
            assertFalse("editing must not repaint a transparent fill",
                    env.resolvedTints.contains(0));
        }
    }

    @Test
    public void deletedPartialPaintsOpaqueTombstoneFillAndDropsRecycledTint() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            ChatMessage own = message("m-1", "hello", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(own), MessageRowPayload.STATUS);
            clearInvocations(f.bubble, f.shape());

            ChatMessage tombstone = tombstoneMessage();
            f.bodyText = "";
            f.binder.bindPartial(f.views, item(tombstone), MessageRowPayload.DELETED);

            GradientDrawable drawable = f.shape();
            verify(drawable).setColor(COLOR_TOMBSTONE);
            verify(drawable).setStroke(8, COLOR_OUTLINE);
            verify(f.bubble).setBackgroundTintList(isNull());
            InOrder order = inOrder(drawable, f.bubble);
            order.verify(drawable).setColor(COLOR_TOMBSTONE);
            order.verify(f.bubble).setBackground(drawable);
            order.verify(f.bubble).setBackgroundTintList(isNull());
            verify(f.shape(), never()).setColor(0);
        }
    }

    @Test
    public void mediaOnlyAndStickerStatusPartialsStayBorderlessAfterFillPass() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            when(f.body.getVisibility()).thenReturn(View.GONE);
            ChatMessage photo = new ChatMessage(
                    "m-photo", "c1", 2L, "me-1", "Me", MessageDto.TYPE_IMAGE, null,
                    null, null, null, 1_000L, "cm-photo", DeliveryStatus.SENT, true,
                    List.of(new AttachmentDto("att-1", "a.png", "image/png", 10L)),
                    List.of(), null, null);
            f.binder.bindPartial(f.views, item(photo), MessageRowPayload.STATUS);

            int[] gradient = ChatBubbleColors.bubbleGradientArgb(ChatColor.DEFAULT, false);
            InOrder order = inOrder(f.shape(), f.bubble);
            order.verify(f.shape()).setColors(aryEq(gradient));
            order.verify(f.bubble).setBackground(f.shape());
            order.verify(f.bubble).setBackgroundTintList(isNull());
            order.verify(f.bubble).setBackground(null);
            order.verify(f.bubble).setBackgroundTintList(isNull());
            order.verify(f.bubble).setPadding(0, 0, 0, 0);
            order.verify(f.bubble).setElevation(0f);
            verify(f.shape(), never()).setColor(anyInt());

            // Sticker rows keep the same borderless contract on STATUS partial rebinds.
            when(f.body.getVisibility()).thenReturn(View.VISIBLE);
            f.bodyText = "sticker";
            ChatMessage sticker = message("m-sticker", "nexachat:sticker:v1 gc-meo-may/hi",
                    true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(sticker), MessageRowPayload.STATUS);
            verify(f.bubble, org.mockito.Mockito.atLeastOnce()).setBackground(isNull());
            verify(f.bubble, org.mockito.Mockito.atLeastOnce()).setBackgroundTintList(isNull());
            verify(f.bubble, org.mockito.Mockito.atLeastOnce()).setPadding(0, 0, 0, 0);
            verify(f.bubble, org.mockito.Mockito.atLeastOnce()).setElevation(0f);
        }
    }

    @Test
    public void reactionsPartialDoesNotTouchBubbleSurface() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            ChatMessage own = message("m-1", "hello", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(own), MessageRowPayload.STATUS);
            clearInvocations(f.bubble, f.shape());

            f.binder.bindPartial(f.views, item(own), MessageRowPayload.REACTIONS);

            verifyNoInteractions(f.bubble, f.shape());
            assertFalse(env.resolvedTints.contains(0));
        }
    }

    @Test
    public void systemRowColorsOnlyAndNeverUsesBubbleShape() {
        RowFixture f = new RowFixture(false);
        stubThemeColors(f.theme);
        try (StaticEnv env = new StaticEnv(false)) {
            f.binder.bindPartial(f.views, item(systemMessage()), MessageRowPayload.STATUS);

            assertTrue("system rows keep their date-separator background",
                    env.drawables.constructed().isEmpty());
            verify(f.bubble, never()).setBackground(any());
            verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_SYSTEM));
        }
    }

    @Test
    public void binderSourceNeverReadsPreviousTintBeforeShape() throws Exception {
        String source = readSource("feature/chat/adapter/MessageBubbleBinder.java");
        assertFalse("bubble fill must never be read back from the view's previous tint",
                source.contains("getBackgroundTintList"));
        int start = source.indexOf("private void applyBubbleShape(");
        int end = source.indexOf("private void applyRowSpacing(", start);
        assertTrue("applyBubbleShape must exist", start >= 0 && end > start);
        String body = source.substring(start, end);
        assertFalse("bubble fill must never be read back from the view's previous tint",
                body.contains("getBackgroundTintList"));
        int paint = body.indexOf("drawable.setColor(resolveBubbleFillColor(");
        int background = body.indexOf("bubble.setBackground(drawable)");
        int tint = body.indexOf("applyBubbleColors(");
        assertTrue("shape must paint the fill resolved from message/theme state", paint > 0);
        assertTrue("outgoing bubbles paint their gradient on the shape",
                body.contains("drawable.setColors(ChatBubbleColors.bubbleGradientArgb("));
        assertTrue("shape must attach the painted drawable", background > paint);
        assertTrue("shape must apply/tint colors after attaching the drawable", tint > background);
        assertFalse("a transparent fallback fill must never be painted",
                body.contains(": 0)"));
        assertTrue("outgoing meta keeps translucency via ChatBubbleRules",
                source.contains("ChatBubbleRules.outgoingMetaAlpha()"));
    }

    // --- Helpers -------------------------------------------------------------------------

    private static ChatMessage message(String id, String content, boolean mine, DeliveryStatus status) {
        return message(id, content, mine, status, null);
    }

    private static ChatMessage message(
            String id, String content, boolean mine, DeliveryStatus status, Long editedAt) {
        return new ChatMessage(
                id, "c1", 2L, mine ? "me-1" : "peer-1", mine ? "Me" : "Peer",
                MessageDto.TYPE_TEXT, content, null, null, null, 1_000L, "cm-" + id,
                status, mine, List.of(), List.of(), editedAt, null);
    }

    private static ChatMessage tombstoneMessage() {
        return new ChatMessage(
                "m-1", "c1", 2L, "me-1", "Me", MessageDto.TYPE_TEXT, "",
                null, null, null, 1_000L, "cm-1", DeliveryStatus.SENT, true,
                List.of(), List.of(), null, 2_000L);
    }

    private static ChatMessage systemMessage() {
        return new ChatMessage(
                "m-sys", "c1", 1L, "u1", "User", "SYSTEM", "CALL|ENDED|12",
                null, null, null, 1_000L, null, DeliveryStatus.SENT, false,
                List.of(), List.of(), null, null);
    }

    private static MessageListItem item(ChatMessage message) {
        return MessageListItem.message(
                message, MessageGroupPosition.SINGLE, false, false, false, false, false, false);
    }

    private static Map<String, String> readColors(File file) throws Exception {
        Map<String, String> colors = new HashMap<>();
        var nodes = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(file).getElementsByTagName("color");
        for (int i = 0; i < nodes.getLength(); i++) {
            var color = (org.w3c.dom.Element) nodes.item(i);
            colors.put(color.getAttribute("name"), color.getTextContent().trim());
        }
        return colors;
    }

    private static String resolveColor(String name, Map<String, String> colors) {
        String value = colors.get(name);
        if (value == null) throw new AssertionError("Missing color " + name);
        if (value.startsWith("@color/")) {
            return resolveColor(value.substring("@color/".length()), colors);
        }
        return value;
    }

    private static int parseColor(String value) {
        String digits = value.substring(1);
        long parsed = Long.parseLong(digits, 16);
        return digits.length() == 6 ? (int) (0xFF000000L | parsed) : (int) parsed;
    }

    private static String readSource(String relativePath) throws Exception {
        String[] candidates = {
                "src/main/java/com/nexachat/" + relativePath,
                "app/src/main/java/com/nexachat/" + relativePath,
                "android/app/src/main/java/com/nexachat/" + relativePath,
                "../app/src/main/java/com/nexachat/" + relativePath
        };
        for (String candidate : candidates) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
