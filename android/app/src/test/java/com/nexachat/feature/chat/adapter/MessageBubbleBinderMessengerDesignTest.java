package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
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
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.nexachat.R;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.ui.support.ReactionPicker;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.support.ReactionChip;
import com.nexachat.feature.chat.model.ChatBubbleColors;
import com.nexachat.feature.chat.model.ReceiptSummary;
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
 * Messenger-style bubble design coverage: gradient surfaces, peer outline,
 * elevation, tail/merge radii, bottom-last group avatars, meta tints,
 * reaction pills and partial rebind restoration for every surface state.
 */
public final class MessageBubbleBinderMessengerDesignTest {

    private static final int COLOR_BUBBLE_OTHER_DAY = 0xFFF3ECF0;
    private static final int COLOR_BUBBLE_OTHER_NIGHT = 0xFF2F2B30;
    private static final int COLOR_OUTGOING_TEXT_DAY = 0xFFFFFCFF;
    private static final int COLOR_OUTGOING_TEXT_NIGHT = 0xFFF6DFF0;
    private static final int COLOR_READ_TICK_DAY = 0xFFC5EEDC;
    private static final int COLOR_READ_TICK_NIGHT = 0xFF8CD6B7;
    private static final int COLOR_ERROR_CONTAINER = 0xFFF9DEDC;
    private static final int COLOR_ON_ERROR_CONTAINER = 0xFF410002;
    private static final int COLOR_ERROR = 0xFFB3261E;
    private static final int COLOR_TERTIARY_CONTAINER = 0xFFEADDFF;
    private static final int COLOR_ON_TERTIARY_CONTAINER = 0xFF21005D;
    private static final int COLOR_SYSTEM = 0xFFE7E0EC;
    private static final int COLOR_TOMBSTONE = 0xFFF7F2FA;
    private static final int COLOR_OUTLINE = 0xFF79747E;
    private static final int COLOR_MENTION = 0xFFE8DEF8;
    private static final int COLOR_ON_MENTION = 0xFF1D192B;
    private static final int COLOR_SURFACE_LOWEST = 0xFFF7F2FA;
    private static final int COLOR_PRIMARY = 0xFF6750A4;
    private static final int COLOR_ON_SURFACE = 0xFF29232B;
    private static final int COLOR_ON_SURFACE_VARIANT = 0xFF49454F;
    private static final int COLOR_PRIMARY_CONTAINER = 0xFFF5DCEC;
    private static final int COLOR_ON_PRIMARY_CONTAINER = 0xFF35082F;

    private static final float OUTER = 22f;
    private static final float JOIN = 10f;
    private static final float TAIL = 8f;
    private static final float ELEVATION_INCOMING = 1f;
    private static final float ELEVATION_OUTGOING = 2f;
    private static final int STROKE_PX = 2;
    private static final float DENSITY = 2f;

    private static final class Env implements AutoCloseable {
        final MockedConstruction<TypedValue> typedValues;
        final MockedConstruction<GradientDrawable> drawables;
        final MockedConstruction<SpannableString> spannables;
        final MockedConstruction<Chip> chips;
        final MockedStatic<ContextCompat> compat;
        final MockedStatic<ColorStateList> colorStateLists;
        final MockedStatic<ViewCompat> viewCompat;
        final MockedStatic<Typeface> typefaces;
        final MockedStatic<ReactionPicker> reactionPickers;
        final MockedStatic<TextUtils> textUtils;
        final Map<Integer, Integer> resourceColors = new HashMap<>();
        final Map<Integer, ColorStateList> listsByColor = new HashMap<>();
        final List<Integer> resolvedTints = new ArrayList<>();
        final List<ColorStateList> prebuiltLists = new ArrayList<>();

        Env(boolean night) {
            for (int i = 0; i < 96; i++) {
                prebuiltLists.add(mock(ColorStateList.class));
            }
            resourceColors.put(R.color.bubble_other,
                    night ? COLOR_BUBBLE_OTHER_NIGHT : COLOR_BUBBLE_OTHER_DAY);
            resourceColors.put(R.color.colorErrorContainer, COLOR_ERROR_CONTAINER);
            resourceColors.put(R.color.chat_bubble_outgoing_text,
                    night ? COLOR_OUTGOING_TEXT_NIGHT : COLOR_OUTGOING_TEXT_DAY);
            resourceColors.put(R.color.chat_bubble_read_tick,
                    night ? COLOR_READ_TICK_NIGHT : COLOR_READ_TICK_DAY);
            resourceColors.put(R.color.colorError, COLOR_ERROR);
            resourceColors.put(R.color.nexa_on_media_meta, COLOR_OUTGOING_TEXT_DAY);
            typedValues = mockConstruction(TypedValue.class);
            drawables = mockConstruction(GradientDrawable.class);
            spannables = mockConstruction(SpannableString.class);
            chips = mockConstruction(Chip.class);
            compat = mockStatic(ContextCompat.class);
            colorStateLists = mockStatic(ColorStateList.class);
            viewCompat = mockStatic(ViewCompat.class);
            typefaces = mockStatic(Typeface.class);
            reactionPickers = mockStatic(ReactionPicker.class);
            textUtils = mockStatic(TextUtils.class);
            when(TextUtils.isEmpty(nullable(CharSequence.class))).thenAnswer(inv -> {
                CharSequence value = inv.getArgument(0);
                return value == null || value.length() == 0;
            });
            when(ContextCompat.getColor(any(Context.class), anyInt())).thenAnswer(inv -> {
                Integer resolved = resourceColors.get(inv.getArgument(1));
                return resolved != null ? resolved : 0xFF334455;
            });
            when(ColorStateList.valueOf(anyInt())).thenAnswer(inv -> listFor(inv.getArgument(0)));
        }

        ColorStateList listFor(int color) {
            ColorStateList existing = listsByColor.get(color);
            if (existing != null) {
                return existing;
            }
            ColorStateList created = mock(ColorStateList.class);
            when(created.getDefaultColor()).thenReturn(color);
            listsByColor.put(color, created);
            resolvedTints.add(color);
            return created;
        }

        @Override
        public void close() {
            textUtils.close();
            reactionPickers.close();
            typefaces.close();
            viewCompat.close();
            colorStateLists.close();
            compat.close();
            chips.close();
            spannables.close();
            drawables.close();
            typedValues.close();
        }
    }

    private static final class Fixture {
        final Context context = mock(Context.class);
        final Resources resources = mock(Resources.class);
        final Resources.Theme theme = mock(Resources.Theme.class);
        final Configuration configuration = mock(Configuration.class);
        final DisplayMetrics metrics = mock(DisplayMetrics.class);
        final View root = mock(View.class);
        final View bubble = mock(View.class);
        final TextView body = mock(TextView.class);
        final AvatarView senderAvatar = mock(AvatarView.class);
        final TextView senderName = mock(TextView.class);
        final View meta = mock(View.class);
        final TextView time = mock(TextView.class);
        final TextView edited = mock(TextView.class);
        final TextView deliveryText = mock(TextView.class);
        final TextView groupReceiptText = mock(TextView.class);
        final CircularProgressIndicator sending = mock(CircularProgressIndicator.class);
        final ImageView deliveryIcon = mock(ImageView.class);
        final ImageView timerIcon = mock(ImageView.class);
        final ImageView starIcon = mock(ImageView.class);
        final AvatarView seenAvatar = mock(AvatarView.class);
        final View reactionsRow = mock(View.class);
        final ChipGroup reactionChipGroup = mock(ChipGroup.class);
        final MessageBubbleBinder binder;
        final MessageRowViews views;
        String bodyText = "";
        final boolean night;

        Fixture(boolean night) {
            this.night = night;
            configuration.uiMode = night
                    ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
            configuration.densityDpi = 420;
            configuration.fontScale = 1f;
            metrics.density = DENSITY;
            when(context.getResources()).thenReturn(resources);
            when(context.getTheme()).thenReturn(theme);
            when(resources.getConfiguration()).thenReturn(configuration);
            when(resources.getDisplayMetrics()).thenReturn(metrics);
            when(resources.getDimension(anyInt())).thenAnswer(inv -> dimension(inv.getArgument(0)));
            when(resources.getDimensionPixelSize(anyInt())).thenAnswer(inv -> {
                int id = inv.getArgument(0);
                if (id == R.dimen.control_stroke_width) return STROKE_PX;
                if (id == R.dimen.bubble_content_inset) return 12;
                return 8;
            });
            when(resources.getString(anyInt())).thenAnswer(inv -> "s" + inv.getArgument(0));
            when(resources.getString(anyInt(), any(Object[].class))).thenAnswer(inv -> "s" + inv.getArgument(0));
            when(context.getString(anyInt())).thenAnswer(inv -> "s" + inv.getArgument(0));
            when(context.getString(anyInt(), any(Object[].class))).thenAnswer(inv -> "s" + inv.getArgument(0));
            when(root.getContext()).thenReturn(context);
            when(root.getResources()).thenReturn(resources);
            when(root.findViewById(R.id.bubbleContainer)).thenReturn(bubble);
            when(root.findViewById(R.id.bubbleMeta)).thenReturn(meta);
            when(root.findViewById(R.id.messageBody)).thenReturn(body);
            when(root.findViewById(R.id.senderName)).thenReturn(senderName);
            when(root.findViewById(R.id.senderAvatar)).thenReturn(senderAvatar);
            when(root.findViewById(R.id.reactionsRow)).thenReturn(reactionsRow);
            when(reactionsRow.findViewById(R.id.reactionChipGroup)).thenReturn(reactionChipGroup);
            when(senderName.getVisibility()).thenReturn(View.GONE);
            when(body.getVisibility()).thenReturn(View.VISIBLE);
            when(body.getText()).thenAnswer(inv -> bodyText);
            when(bubble.getLayoutDirection()).thenReturn(View.LAYOUT_DIRECTION_LTR);
            when(meta.findViewById(R.id.timeLabel)).thenReturn(time);
            when(meta.findViewById(R.id.editedLabel)).thenReturn(edited);
            when(meta.findViewById(R.id.deliveryIcon)).thenReturn(deliveryIcon);
            when(meta.findViewById(R.id.timerIcon)).thenReturn(timerIcon);
            when(meta.findViewById(R.id.starIcon)).thenReturn(starIcon);
            when(meta.findViewById(R.id.deliveryStatusText)).thenReturn(deliveryText);
            when(meta.findViewById(R.id.groupReceiptText)).thenReturn(groupReceiptText);
            when(meta.findViewById(R.id.sendingProgress)).thenReturn(sending);
            when(meta.findViewById(R.id.seenAvatar1)).thenReturn(seenAvatar);
            SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            binder = new MessageBubbleBinder(format, null, null);
            views = MessageRowViews.of(root);
            when(root.getTag(R.id.tag_message_row_views)).thenReturn(views);
        }

        GradientDrawable shape() {
            return (GradientDrawable) views.bubbleShape();
        }

        void stubTheme() {
            stubThemeColor(theme, com.google.android.material.R.attr.colorTertiaryContainer,
                    COLOR_TERTIARY_CONTAINER);
            stubThemeColor(theme, com.google.android.material.R.attr.colorSurfaceVariant, COLOR_SYSTEM);
            stubThemeColor(theme, com.google.android.material.R.attr.colorSurfaceContainerLow,
                    COLOR_TOMBSTONE);
            stubThemeColor(theme, com.google.android.material.R.attr.colorSurfaceContainerLowest,
                    COLOR_SURFACE_LOWEST);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOutlineVariant, COLOR_OUTLINE);
            stubThemeColor(theme, com.google.android.material.R.attr.colorSecondaryContainer,
                    COLOR_MENTION);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOnSurface, COLOR_ON_SURFACE);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOnSurfaceVariant,
                    COLOR_ON_SURFACE_VARIANT);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOnTertiaryContainer,
                    COLOR_ON_TERTIARY_CONTAINER);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOnSecondaryContainer,
                    COLOR_ON_MENTION);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOnErrorContainer,
                    COLOR_ON_ERROR_CONTAINER);
            stubThemeColor(theme, androidx.appcompat.R.attr.colorError, COLOR_ERROR);
            stubThemeColor(theme, androidx.appcompat.R.attr.colorPrimary, COLOR_PRIMARY);
            stubThemeColor(theme, com.google.android.material.R.attr.colorPrimaryContainer,
                    COLOR_PRIMARY_CONTAINER);
            stubThemeColor(theme, com.google.android.material.R.attr.colorOnPrimaryContainer,
                    COLOR_ON_PRIMARY_CONTAINER);
        }
    }

    private static float dimension(int id) {
        if (id == R.dimen.corner_bubble_outer) return OUTER;
        if (id == R.dimen.corner_bubble_join) return JOIN;
        if (id == R.dimen.corner_bubble_tail) return TAIL;
        if (id == R.dimen.bubble_elevation_incoming) return ELEVATION_INCOMING;
        if (id == R.dimen.bubble_elevation_outgoing) return ELEVATION_OUTGOING;
        if (id == R.dimen.corner_full) return 999f;
        if (id == R.dimen.corner_xl) return 16f;
        if (id == R.dimen.reaction_pill_height) return 24f;
        if (id == R.dimen.chip_min_height) return 32f;
        if (id == R.dimen.space_xs) return 4f;
        if (id == R.dimen.min_touch_target) return 48f;
        return 8f;
    }

    private static void stubThemeColor(Resources.Theme theme, int attr, int argb) {
        when(theme.resolveAttribute(eq(attr), any(TypedValue.class), eq(true))).thenAnswer(inv -> {
            TypedValue value = inv.getArgument(1);
            value.resourceId = 0;
            value.data = argb;
            return true;
        });
    }

    // --- Outgoing gradient ---------------------------------------------------------------

    @Test
    public void outgoingBubblePaintsTwoStopGradientDerivedFromSelectedChatColor() {
        for (boolean night : new boolean[] {false, true}) {
            Fixture f = new Fixture(night);
            f.stubTheme();
            try (Env env = new Env(night)) {
                f.binder.setChatColor(ChatColor.PLUM);
                ChatMessage own = textMessage("m-own", "hello", true, DeliveryStatus.SENT);
                f.binder.bindPartial(f.views, item(own, MessageGroupPosition.SINGLE, false), MessageRowPayload.STATUS);

                int[] plum = ChatBubbleColors.bubbleGradientArgb(ChatColor.PLUM, night);
                verify(f.shape()).setColors(aryEq(plum));
                verify(f.shape()).setOrientation(GradientDrawable.Orientation.TL_BR);
                verify(f.shape()).setStroke(0, 0);
                verify(f.shape(), never()).setColor(anyInt());
                verify(f.shape()).setCornerRadii(aryEq(new float[] {
                        OUTER, OUTER, OUTER, OUTER, TAIL, TAIL, OUTER, OUTER}));
                verify(f.bubble).setElevation(ELEVATION_OUTGOING);
                verify(f.bubble).setBackground(f.shape());
                verify(f.bubble).setBackgroundTintList(isNull());
                verify(f.bubble, never()).setBackgroundTintList(any(ColorStateList.class));
                assertFalse("a transparent tint must never be applied",
                        env.resolvedTints.contains(0));
                assertFalse(env.resolvedTints.contains(plum[0]));
                assertFalse(env.resolvedTints.contains(plum[1]));

                // Switching chat color repaints the next bind with the new gradient stops.
                clearInvocations(f.bubble, f.shape());
                f.binder.setChatColor(ChatColor.TEAL);
                f.binder.bindPartial(f.views, item(own, MessageGroupPosition.SINGLE, false), MessageRowPayload.STATUS);
                int[] teal = ChatBubbleColors.bubbleGradientArgb(ChatColor.TEAL, night);
                assertFalse(java.util.Arrays.equals(plum, teal));
                verify(f.shape()).setColors(aryEq(teal));
                verify(f.bubble).setBackgroundTintList(isNull());
            }
        }
    }

    @Test
    public void outgoingGradientMirrorsAndMergesForRtlGroupedRuns() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            when(f.bubble.getLayoutDirection()).thenReturn(View.LAYOUT_DIRECTION_RTL);
            ChatMessage first = textMessage("m-1", "first", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(first, MessageGroupPosition.FIRST, false), MessageRowPayload.STATUS);
            // RTL puts the own sender side on the left: join bottom-left, gradient TR_BL.
            verify(f.shape()).setOrientation(GradientDrawable.Orientation.TR_BL);
            verify(f.shape()).setCornerRadii(aryEq(new float[] {
                    OUTER, OUTER, OUTER, OUTER, OUTER, OUTER, JOIN, JOIN}));
            clearInvocations(f.bubble, f.shape());

            ChatMessage last = textMessage("m-2", "last", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, item(last, MessageGroupPosition.LAST, false), MessageRowPayload.STATUS);
            verify(f.shape()).setOrientation(GradientDrawable.Orientation.TR_BL);
            verify(f.shape()).setCornerRadii(aryEq(new float[] {
                    JOIN, JOIN, OUTER, OUTER, OUTER, OUTER, TAIL, TAIL}));
            verify(f.bubble).setBackgroundTintList(isNull());
        }
    }

    // --- Incoming, error, pulsing, tombstone --------------------------------------------

    @Test
    public void incomingBubbleGetsBlushFillSubtleOutlineAndGentleElevation() {
        for (boolean night : new boolean[] {false, true}) {
            Fixture f = new Fixture(night);
            f.stubTheme();
            try (Env env = new Env(night)) {
                ChatMessage peer = textMessage("m-peer", "hi", false, DeliveryStatus.SENT);
                f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.FIRST, true), MessageRowPayload.STATUS);
                int peerFill = night ? COLOR_BUBBLE_OTHER_NIGHT : COLOR_BUBBLE_OTHER_DAY;
                // LTR incoming sends its tail to the left, so the join is bottom-left.
                verify(f.shape()).setCornerRadii(aryEq(new float[] {
                        OUTER, OUTER, OUTER, OUTER, OUTER, OUTER, JOIN, JOIN}));
                verify(f.shape()).setColor(peerFill);
                verify(f.shape()).setStroke(STROKE_PX, COLOR_OUTLINE);
                verify(f.shape(), never()).setColors(any());
                verify(f.bubble).setElevation(ELEVATION_INCOMING);
                verify(f.bubble).setBackgroundTintList(env.listFor(peerFill));
                clearInvocations(f.bubble, f.shape());

                when(f.bubble.getLayoutDirection()).thenReturn(View.LAYOUT_DIRECTION_RTL);
                ChatMessage single = textMessage("m-single", "hi again", false, DeliveryStatus.SENT);
                f.binder.bindPartial(f.views, item(single, MessageGroupPosition.SINGLE, true), MessageRowPayload.STATUS);
                // RTL incoming tail moves to the right.
                verify(f.shape()).setCornerRadii(aryEq(new float[] {
                        OUTER, OUTER, OUTER, OUTER, TAIL, TAIL, OUTER, OUTER}));
                verify(f.shape()).setStroke(STROKE_PX, COLOR_OUTLINE);
            }
        }
    }

    @Test
    public void failedPulsingAndTombstoneStatesUseTheirOwnChrome() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            ChatMessage failed = textMessage("m-fail", "oops", true, DeliveryStatus.FAILED);
            f.binder.bindPartial(f.views, item(failed, MessageGroupPosition.SINGLE, false), MessageRowPayload.STATUS);
            verify(f.shape()).setColor(COLOR_ERROR_CONTAINER);
            verify(f.shape()).setStroke(STROKE_PX, COLOR_ERROR);
            verify(f.shape(), never()).setColors(any());
            verify(f.bubble).setElevation(ELEVATION_INCOMING);
            verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_ERROR_CONTAINER));
            clearInvocations(f.bubble, f.shape());

            ChatMessage own = textMessage("m-own", "hello", true, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, MessageListItem.message(
                            own, MessageGroupPosition.SINGLE, false, false, false, true),
                    MessageRowPayload.STATUS);
            verify(f.shape()).setColor(COLOR_TERTIARY_CONTAINER);
            verify(f.shape()).setStroke(0, 0);
            verify(f.shape(), never()).setColors(any());
            verify(f.bubble).setElevation(ELEVATION_INCOMING);
            verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_TERTIARY_CONTAINER));
            clearInvocations(f.bubble, f.shape());

            ChatMessage tombstone = tombstoneMessage();
            f.binder.bindPartial(f.views, item(tombstone, MessageGroupPosition.SINGLE, false), MessageRowPayload.STATUS);
            verify(f.shape()).setColor(COLOR_TOMBSTONE);
            verify(f.shape()).setStroke(STROKE_PX, COLOR_OUTLINE);
            verify(f.shape(), never()).setColors(any());
            verify(f.bubble).setElevation(0f);
            verify(f.bubble).setBackgroundTintList(isNull());
            verify(f.bubble, never()).getBackgroundTintList();
        }
    }

    // --- Group identity / avatar --------------------------------------------------------

    @Test
    public void groupAvatarShowsOnLastAndSingleWithSenderProfile() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            f.binder.setPeerSeenProfile("QA Group", null, true);
            f.binder.setGroupMembers(List.of(new GroupMember(
                    "peer-1", "Peer Group Name", null, "https://cdn.example.test/peer.png", null)));
            ChatMessage peer = textMessage("m-peer", "group hi", false, DeliveryStatus.SENT);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.FIRST, true), MessageRowPayload.SENDER);
            verify(f.senderAvatar).setVisibility(View.INVISIBLE);
            verify(f.senderAvatar, never()).setName(any());
            verify(f.senderAvatar, never()).setAvatarUrl(any());
            verify(f.senderName).setVisibility(View.VISIBLE);
            verify(f.senderName).setText("Peer Group Name");
            clearInvocations(f.senderAvatar, f.senderName);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.LAST, false), MessageRowPayload.SENDER);
            verify(f.senderAvatar).setVisibility(View.VISIBLE);
            verify(f.senderAvatar).setName("Peer Group Name");
            verify(f.senderAvatar).setAvatarUrl("https://cdn.example.test/peer.png");
            verify(f.senderName).setVisibility(View.GONE);
            clearInvocations(f.senderAvatar, f.senderName);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.MIDDLE, false), MessageRowPayload.SENDER);
            verify(f.senderAvatar).setVisibility(View.INVISIBLE);
            verify(f.senderName).setVisibility(View.GONE);
            clearInvocations(f.senderAvatar, f.senderName);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.SINGLE, true), MessageRowPayload.SENDER);
            verify(f.senderAvatar).setVisibility(View.VISIBLE);
            verify(f.senderAvatar).setName("Peer Group Name");
            verify(f.senderAvatar).setAvatarUrl("https://cdn.example.test/peer.png");
            verify(f.senderName).setVisibility(View.VISIBLE);
        }
    }

    @Test
    public void directChatAvatarUsesPeerSeenProfileOnLastBubbleOnly() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            f.binder.setPeerSeenProfile("Direct Peer", null, false);
            ChatMessage peer = textMessage("m-peer", "dm hi", false, DeliveryStatus.SENT);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.FIRST, false), MessageRowPayload.SENDER);
            verify(f.senderAvatar).setVisibility(View.INVISIBLE);
            verify(f.senderAvatar, never()).setName(any());
            verify(f.senderAvatar, never()).setAvatarUrl(any());
            clearInvocations(f.senderAvatar);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.LAST, false), MessageRowPayload.SENDER);
            verify(f.senderAvatar).setVisibility(View.VISIBLE);
            verify(f.senderAvatar).setName("Direct Peer");
            verify(f.senderAvatar).setAvatarUrl(null);
        }
    }

    @Test
    public void senderPartialRefreshesSpacingCornersAvatarAndMetaTogether() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            f.binder.setPeerSeenProfile("QA Group", null, true);
            f.binder.setGroupMembers(List.of(new GroupMember(
                    "peer-1", "Peer Group Name", null, "https://cdn.example.test/peer.png", null)));
            ChatMessage peer = textMessage("m-peer", "group hi", false, DeliveryStatus.SENT);

            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.FIRST, true), MessageRowPayload.SENDER);
            verify(f.root).setPadding(0, Math.round(5 * DENSITY), 0, Math.round(1 * DENSITY));
            verify(f.shape()).setCornerRadii(aryEq(new float[] {
                    OUTER, OUTER, OUTER, OUTER, OUTER, OUTER, JOIN, JOIN}));
            verify(f.senderAvatar).setVisibility(View.INVISIBLE);
            clearInvocations(f.bubble, f.root, f.shape(), f.senderAvatar, f.senderName);

            // Group position changes FIRST -> LAST on the SENDER partial payload.
            f.binder.bindPartial(f.views, item(peer, MessageGroupPosition.LAST, false), MessageRowPayload.SENDER);
            verify(f.root).setPadding(0, Math.round(1 * DENSITY), 0, Math.round(5 * DENSITY));
            verify(f.shape()).setColor(COLOR_BUBBLE_OTHER_DAY);
            verify(f.shape()).setStroke(STROKE_PX, COLOR_OUTLINE);
            verify(f.shape()).setCornerRadii(aryEq(new float[] {
                    JOIN, JOIN, OUTER, OUTER, OUTER, OUTER, TAIL, TAIL}));
            verify(f.shape(), never()).setColors(any());
            verify(f.bubble).setBackground(f.shape());
            verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_BUBBLE_OTHER_DAY));
            verify(f.senderAvatar).setVisibility(View.VISIBLE);
            verify(f.senderAvatar).setName("Peer Group Name");
            verify(f.senderAvatar).setAvatarUrl("https://cdn.example.test/peer.png");
            verify(f.senderName).setVisibility(View.GONE);
            verify(f.time, atLeastOnce()).setTextColor(COLOR_ON_SURFACE_VARIANT);
        }
    }

    // --- Meta row ------------------------------------------------------------------------

    private static MessageListItem metaItem(ChatMessage message, boolean starred, boolean pulsing) {
        return MessageListItem.message(message, MessageGroupPosition.SINGLE, false, false, false,
                pulsing, starred, false);
    }

    @Test
    public void outgoingMetaUsesTranslucentWhiteAndReadAccent() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            ChatMessage sent = new ChatMessage("m-own", "c1", 2L, "me-1", "Me",
                    MessageDto.TYPE_TEXT, "hello", null, null, null, 1_000L, "cm-1",
                    DeliveryStatus.SENT, true, List.of(), List.of(), 2_000L, null);
            f.binder.bindPartial(f.views, metaItem(sent, true, false), MessageRowPayload.META);

            verify(f.time).setTextColor(COLOR_OUTGOING_TEXT_DAY);
            verify(f.time).setAlpha(0.80f);
            verify(f.edited).setVisibility(View.VISIBLE);
            verify(f.edited).setTextColor(COLOR_OUTGOING_TEXT_DAY);
            verify(f.edited).setAlpha(0.80f);
            verify(f.starIcon).setVisibility(View.VISIBLE);
            verify(f.starIcon).setImageTintList(env.listFor(COLOR_OUTGOING_TEXT_DAY));
            verify(f.starIcon).setAlpha(0.80f);
            verify(f.deliveryIcon).setVisibility(View.VISIBLE);
            verify(f.deliveryIcon).setImageResource(R.drawable.ic_check);
            verify(f.deliveryIcon, atLeastOnce()).setImageTintList(env.listFor(COLOR_OUTGOING_TEXT_DAY));
            verify(f.deliveryIcon).setAlpha(0.80f);
            clearInvocations(f.time, f.deliveryIcon, f.seenAvatar);

            // Read receipt in a direct chat: peer mini avatar, time still translucent white.
            f.binder.setPeerSeenProfile("Direct Peer", null, false);
            ChatMessage read = new ChatMessage("m-read", "c1", 3L, "me-1", "Me",
                    MessageDto.TYPE_TEXT, "read", null, null, null, 1_000L, "cm-2",
                    DeliveryStatus.READ, true, List.of(), List.of(), null, null);
            f.binder.bindPartial(f.views, metaItem(read, false, false), MessageRowPayload.META);
            verify(f.time).setTextColor(COLOR_OUTGOING_TEXT_DAY);
            verify(f.time).setAlpha(0.80f);
            verify(f.seenAvatar).setVisibility(View.VISIBLE);
            verify(f.seenAvatar).setName("Direct Peer");
            verify(f.seenAvatar).setContentDescription("s" + R.string.receipt_seen_by_name);
            verify(f.deliveryIcon, never()).setImageResource(R.drawable.ic_visibility);
            clearInvocations(f.time, f.deliveryIcon, f.seenAvatar);

            // Group read receipt falls back to the visibility glyph in the read-tick accent.
            f.binder.setPeerSeenProfile("Direct Peer", null, true);
            f.binder.bindPartial(f.views, metaItem(read, false, false), MessageRowPayload.META);
            verify(f.deliveryIcon).setVisibility(View.VISIBLE);
            verify(f.deliveryIcon).setImageResource(R.drawable.ic_visibility);
            verify(f.deliveryIcon).setImageTintList(env.listFor(COLOR_READ_TICK_DAY));
            verify(f.deliveryIcon, atLeastOnce()).setAlpha(1.0f);
            verify(f.time).setAlpha(0.80f);
        }
    }

    @Test
    public void groupReceiptSummaryShowsNamesInWrappingTextAndHidesGenericDeliveryIcons() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            ChatMessage own = textMessage("m-own", "hello", true, DeliveryStatus.SENT);
            ReceiptSummary both = new ReceiptSummary(List.of("An"), List.of("Binh", "Chi"));
            when(f.groupReceiptText.getText()).thenReturn("Seen: An · Not seen: Binh, Chi");
            f.binder.bindPartial(f.views, MessageListItem.message(
                            own, MessageGroupPosition.SINGLE, false, false, false, false, false, false,
                            both),
                    MessageRowPayload.META);

            verify(f.groupReceiptText).setVisibility(View.VISIBLE);
            verify(f.groupReceiptText).setText("s" + R.string.receipt_seen_and_unseen);
            verify(f.groupReceiptText).setTextColor(COLOR_OUTGOING_TEXT_DAY);
            verify(f.groupReceiptText, atLeastOnce()).setAlpha(1.0f);
            verify(f.groupReceiptText, atLeastOnce()).setAlpha(0.80f);
            verify(f.deliveryIcon, atLeastOnce()).setVisibility(View.GONE);
            verify(f.seenAvatar, atLeastOnce()).setVisibility(View.GONE);
            verify(f.deliveryText, atLeastOnce()).setVisibility(View.GONE);
            verify(f.root).setContentDescription("Seen: An · Not seen: Binh, Chi");
            assertTrue("names are included in the row announcement",
                    f.groupReceiptText.getText().toString().contains("An")
                            && f.groupReceiptText.getText().toString().contains("Binh"));

            clearInvocations(f.groupReceiptText, f.context);
            ReceiptSummary seenOnly = new ReceiptSummary(List.of("An", "Binh"), List.of());
            f.binder.bindPartial(f.views, MessageListItem.message(
                            own, MessageGroupPosition.SINGLE, false, false, false, false, false, false,
                            seenOnly),
                    MessageRowPayload.META);
            verify(f.groupReceiptText).setText("s" + R.string.receipt_seen_names);

            clearInvocations(f.groupReceiptText);
            ReceiptSummary unseenOnly = new ReceiptSummary(List.of(), List.of("Chi"));
            f.binder.bindPartial(f.views, MessageListItem.message(
                            own, MessageGroupPosition.SINGLE, false, false, false, false, false, false,
                            unseenOnly),
                    MessageRowPayload.META);
            verify(f.groupReceiptText).setText("s" + R.string.receipt_unseen_names);

            clearInvocations(f.groupReceiptText);
            f.binder.bindPartial(f.views, MessageListItem.message(
                            own, MessageGroupPosition.SINGLE, false, false, false, false, false, false,
                            null),
                    MessageRowPayload.META);
            verify(f.groupReceiptText, atLeastOnce()).setVisibility(View.GONE);
            verify(f.groupReceiptText, never()).setText(any(CharSequence.class));
        }
    }

    @Test
    public void incomingFailedMentionAndTombstoneMetaUseReadableTints() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        f.binder.setCurrentUserId("me-1");
        try (Env env = new Env(false)) {
            ChatMessage peer = textMessage("m-peer", "hi", false, DeliveryStatus.SENT);
            f.binder.bindPartial(f.views, metaItem(peer, false, false), MessageRowPayload.META);
            verify(f.time).setTextColor(COLOR_ON_SURFACE_VARIANT);
            verify(f.time).setAlpha(1.0f);
            clearInvocations(f.time, f.deliveryText, f.deliveryIcon);

            ChatMessage failed = textMessage("m-fail", "oops", true, DeliveryStatus.FAILED);
            f.binder.bindPartial(f.views, metaItem(failed, false, false), MessageRowPayload.META);
            verify(f.time).setTextColor(COLOR_ON_ERROR_CONTAINER);
            verify(f.time).setAlpha(1.0f);
            verify(f.deliveryText).setTextColor(COLOR_ERROR);
            verify(f.deliveryText).setAlpha(1.0f);
            clearInvocations(f.time, f.deliveryText);

            ChatMessage tombstone = tombstoneMessage();
            f.binder.bindPartial(f.views, metaItem(tombstone, false, false), MessageRowPayload.META);
            verify(f.time).setTextColor(COLOR_ON_SURFACE_VARIANT);
            verify(f.time).setAlpha(1.0f);
            clearInvocations(f.time);

            // Mentioned peer message meta follows the mention highlight container.
            ChatMessage mentioned = new ChatMessage("m-mention", "c1", 2L, "peer-1", "Peer",
                    MessageDto.TYPE_TEXT, "@me hi", null, null, null, 1_000L, "cm-m",
                    DeliveryStatus.SENT, false, List.of(), List.of(), null, null,
                    List.of(new MessageMention("me-1", 0, 3)), false);
            f.binder.bindPartial(f.views, metaItem(mentioned, false, false), MessageRowPayload.META);
            verify(f.time).setTextColor(COLOR_ON_MENTION);
            verify(f.time).setAlpha(1.0f);
        }
    }

    // --- Reactions -----------------------------------------------------------------------

    @Test
    public void reactionChipsUseCrispPillSurfaceStrokeAndElevation() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            ChatMessage message = new ChatMessage("m-1", "c1", 2L, "me-1", "Me",
                    MessageDto.TYPE_TEXT, "hello", null, null, null, 1_000L, "cm-1",
                    DeliveryStatus.SENT, true, List.of(), List.of(), null, null);
            ChatMessage reacted = new ChatMessage("m-1", "c1", 2L, "me-1", "Me",
                    MessageDto.TYPE_TEXT, "hello", null, null, null, 1_000L, "cm-1",
                    DeliveryStatus.SENT, true, List.of(),
                    List.of(new ReactionChip("❤️", 2, true), new ReactionChip("😂", 1, false)),
                    null, null);
            assertEquals("reaction-only change must classify as REACTIONS",
                    MessageRowPayload.REACTIONS,
                    MessageRowPayload.classify(metaItem(message, false, false), metaItem(reacted, false, false)));

            f.binder.bindPartial(f.views, metaItem(reacted, false, false), MessageRowPayload.REACTIONS);
            verify(f.reactionsRow).setVisibility(View.VISIBLE);
            List<Chip> chips = env.chips.constructed();
            assertEquals(2, chips.size());
            Chip mine = chips.get(0);
            verify(mine).setText("s" + R.string.a11y_reaction_chip);
            verify(mine).setContentDescription("s" + R.string.a11y_reaction_chip_by_me);
            verify(mine).setCheckable(false);
            verify(mine).setClickable(true);
            verify(mine).setChipCornerRadius(999f);
            verify(mine).setChipBackgroundColor(env.listFor(COLOR_MENTION));
            verify(mine).setTextColor(COLOR_ON_MENTION);
            verify(mine).setChipStrokeWidth(DENSITY);
            verify(mine).setChipStrokeColor(env.listFor(COLOR_PRIMARY));
            verify(mine).setElevation(DENSITY * 2f);
            verify(mine).setEnsureMinTouchTargetSize(true);
            verify(mine).setChipMinHeight(24f);
            verify(f.reactionChipGroup).addView(mine);

            Chip other = chips.get(1);
            verify(other).setText("s" + R.string.a11y_reaction_chip);
            verify(other, never()).setContentDescription(any());
            verify(other).setChipBackgroundColor(env.listFor(COLOR_SURFACE_LOWEST));
            verify(other).setTextColor(COLOR_ON_SURFACE_VARIANT);
            verify(other).setChipStrokeWidth(DENSITY);
            verify(other).setChipStrokeColor(env.listFor(COLOR_OUTLINE));
            verify(other).setElevation(DENSITY * 2f);
            verify(other).setCheckable(false);
            verify(other).setClickable(true);
            verify(other).setEnsureMinTouchTargetSize(true);
            verify(f.reactionChipGroup).addView(other);
        }
    }

    @Test
    public void largeFontReactionChipsKeepTheLargerMinimumHeight() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        f.configuration.fontScale = 1.5f;
        try (Env env = new Env(false)) {
            ChatMessage reacted = new ChatMessage("m-1", "c1", 2L, "peer-1", "Peer",
                    MessageDto.TYPE_TEXT, "hello", null, null, null, 1_000L, "cm-1",
                    DeliveryStatus.SENT, false, List.of(),
                    List.of(new ReactionChip("❤️", 1, false)), null, null);
            f.binder.bindPartial(f.views, metaItem(reacted, false, false), MessageRowPayload.REACTIONS);
            Chip chip = env.chips.constructed().get(0);
            verify(chip).setChipMinHeight(32f);
            verify(chip).setEnsureMinTouchTargetSize(true);
            verify(chip).setChipCornerRadius(999f);
        }
    }

    // --- Mention / borderless transitions ------------------------------------------------

    @Test
    public void mentionPartialRestoresHighlightAndClearsBackToBorderlessForMedia() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        f.bodyText = "";
        f.binder.setCurrentUserId("me-1");
        try (Env env = new Env(false)) {
            when(f.body.getVisibility()).thenReturn(View.GONE);
            ChatMessage photo = new ChatMessage("m-photo", "c1", 2L, "peer-1", "Peer",
                    MessageDto.TYPE_IMAGE, null, null, null, null, 1_000L, "cm-photo",
                    DeliveryStatus.SENT, false,
                    List.of(new AttachmentDto("att-1", "a.png", "image/png", 10L)),
                    List.of(), null, null);
            ChatMessage mentionedPhoto = new ChatMessage("m-photo", "c1", 2L, "peer-1", "Peer",
                    MessageDto.TYPE_IMAGE, null, null, null, null, 1_000L, "cm-photo",
                    DeliveryStatus.SENT, false,
                    List.of(new AttachmentDto("att-1", "a.png", "image/png", 10L)),
                    List.of(), null, null, List.of(new MessageMention("me-1", 0, 3)), false);

            // Mentioned media keeps the highlighted bubble frame.
            f.binder.bindPartial(f.views, item(mentionedPhoto, MessageGroupPosition.SINGLE, false),
                    MessageRowPayload.MENTIONS);
            InOrder highlighted = inOrder(f.shape(), f.bubble);
            highlighted.verify(f.shape()).setColor(COLOR_BUBBLE_OTHER_DAY);
            highlighted.verify(f.shape()).setStroke(STROKE_PX, COLOR_OUTLINE);
            highlighted.verify(f.bubble).setBackground(f.shape());
            highlighted.verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_BUBBLE_OTHER_DAY));
            highlighted.verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_MENTION));
            verify(f.bubble, never()).setPadding(0, 0, 0, 0);
            clearInvocations(f.bubble, f.shape());

            // Clearing the mention returns the photo to its borderless rounded frame.
            f.binder.bindPartial(f.views, item(photo, MessageGroupPosition.SINGLE, false),
                    MessageRowPayload.MENTIONS);
            InOrder borderless = inOrder(f.shape(), f.bubble);
            borderless.verify(f.shape()).setColor(COLOR_BUBBLE_OTHER_DAY);
            borderless.verify(f.bubble).setBackground(f.shape());
            borderless.verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_BUBBLE_OTHER_DAY));
            borderless.verify(f.bubble).setBackground(null);
            borderless.verify(f.bubble).setBackgroundTintList(null);
            borderless.verify(f.bubble).setPadding(0, 0, 0, 0);
            borderless.verify(f.bubble).setElevation(0f);
            verify(f.shape(), never()).setColors(any());
        }
    }

    @Test
    public void mediaOnlyStickerAndSystemRowsNeverKeepGradientOrElevation() {
        Fixture f = new Fixture(false);
        f.stubTheme();
        try (Env env = new Env(false)) {
            when(f.body.getVisibility()).thenReturn(View.GONE);
            ChatMessage ownPhoto = new ChatMessage("m-photo", "c1", 2L, "me-1", "Me",
                    MessageDto.TYPE_IMAGE, null, null, null, null, 1_000L, "cm-photo",
                    DeliveryStatus.SENT, true,
                    List.of(new AttachmentDto("att-1", "a.png", "image/png", 10L)),
                    List.of(), null, null);
            f.binder.bindPartial(f.views, item(ownPhoto, MessageGroupPosition.SINGLE, false),
                    MessageRowPayload.STATUS);
            int[] gradient = ChatBubbleColors.bubbleGradientArgb(ChatColor.DEFAULT, false);
            InOrder order = inOrder(f.shape(), f.bubble);
            order.verify(f.shape()).setColors(aryEq(gradient));
            order.verify(f.bubble).setElevation(ELEVATION_OUTGOING);
            order.verify(f.bubble).setBackground(f.shape());
            order.verify(f.bubble).setBackgroundTintList(isNull());
            order.verify(f.bubble).setBackground(null);
            order.verify(f.bubble).setBackgroundTintList(isNull());
            order.verify(f.bubble).setPadding(0, 0, 0, 0);
            order.verify(f.bubble).setElevation(0f);
            clearInvocations(f.bubble, f.shape());

            ChatMessage system = new ChatMessage("m-sys", "c1", 1L, "u1", "User", "SYSTEM",
                    "CALL|ENDED|12", null, null, null, 1_000L, null, DeliveryStatus.SENT, false,
                    List.of(), List.of(), null, null);
            f.binder.bindPartial(f.views, item(system, MessageGroupPosition.SINGLE, false),
                    MessageRowPayload.STATUS);
            verify(f.shape(), never()).setColors(any());
            verify(f.shape(), never()).setColor(anyInt());
            verify(f.bubble).setElevation(0f);
            verify(f.bubble).setBackgroundTintList(env.listFor(COLOR_SYSTEM));
            verify(f.bubble, never()).setBackground(any());
        }
    }

    // --- Helpers -------------------------------------------------------------------------

    private static ChatMessage textMessage(String id, String content, boolean mine, DeliveryStatus status) {
        return new ChatMessage(id, "c1", 2L, mine ? "me-1" : "peer-1", mine ? "Me" : "Peer",
                MessageDto.TYPE_TEXT, content, null, null, null, 1_000L, "cm-" + id,
                status, mine, List.of(), List.of(), null, null);
    }

    private static ChatMessage tombstoneMessage() {
        return new ChatMessage("m-tomb", "c1", 2L, "me-1", "Me", MessageDto.TYPE_TEXT, "",
                null, null, null, 1_000L, "cm-tomb", DeliveryStatus.SENT, true,
                List.of(), List.of(), null, 2_000L);
    }

    private static MessageListItem item(ChatMessage message, MessageGroupPosition position,
            boolean showSenderName) {
        return MessageListItem.message(message, position, showSenderName, false, false, false);
    }
}
