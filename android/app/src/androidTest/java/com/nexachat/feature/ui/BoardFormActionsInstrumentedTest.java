package com.nexachat.feature.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.LocaleList;
import android.text.Layout;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.core.ui.components.EmptyStateView;
import com.nexachat.res.QuantityStrings;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class BoardFormActionsInstrumentedTest {
    @Test
    public void englishBoardFormActionsFitAtLargeTextSize() throws Exception {
        runWithLargeText(Locale.ENGLISH, BoardFormActionsInstrumentedTest::assertActionsFit);
    }

    @Test
    public void vietnameseBoardFormActionsFitAtLargeTextSize() throws Exception {
        runWithLargeText(Locale.forLanguageTag("vi"), BoardFormActionsInstrumentedTest::assertActionsFit);
    }

    @Test
    public void englishPollFooterFitsAtLargeTextSize() throws Exception {
        runWithLargeText(Locale.ENGLISH, BoardFormActionsInstrumentedTest::assertPollFooterFits);
    }

    @Test
    public void vietnamesePollFooterFitsAtLargeTextSize() throws Exception {
        runWithLargeText(Locale.forLanguageTag("vi"), BoardFormActionsInstrumentedTest::assertPollFooterFits);
    }

    @Test
    public void englishBoardEmptyActionsStayReachableAtLargeTextSize() throws Exception {
        runWithLargeText(Locale.ENGLISH, BoardFormActionsInstrumentedTest::assertEmptyActionsReachable);
    }

    @Test
    public void vietnameseBoardEmptyActionsStayReachableAtLargeTextSize() throws Exception {
        runWithLargeText(Locale.forLanguageTag("vi"), BoardFormActionsInstrumentedTest::assertEmptyActionsReachable);
    }

    private static void runWithLargeText(Locale locale, Consumer<Context> assertions) throws Exception {
        FutureTask<Void> check = new FutureTask<>(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            Configuration config = new Configuration(app.getResources().getConfiguration());
            config.setLocales(new LocaleList(locale));
            config.orientation = Configuration.ORIENTATION_PORTRAIT;
            config.screenWidthDp = 320;
            config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
            config.fontScale = 2f;
            Context themed = new ContextThemeWrapper(app.createConfigurationContext(config),
                    R.style.Theme_NexaChat_Views);
            assertions.accept(themed);
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check);
        check.get(10, TimeUnit.SECONDS);
    }

    private static void assertActionsFit(Context context) {
        View pollSheet = LayoutInflater.from(context).inflate(R.layout.sheet_create_poll, null);
        measureSheet(pollSheet);
        assertActionFit(pollSheet.findViewById(R.id.pollCreateSubmit));
        assertReminderEditorFits(context);
    }

    private static void assertEmptyActionsReachable(Context context) {
        assertEmptyActionReachable(context, R.layout.fragment_poll, R.id.pollEmpty, R.id.pollAdd,
                R.drawable.ic_format_list_bulleted, R.string.poll_empty, R.string.poll_empty_hint, R.string.poll_add);
        assertEmptyActionReachable(context, R.layout.fragment_reminder, R.id.reminderEmpty, R.id.reminderAdd,
                R.drawable.ic_hourglass_top, R.string.reminder_empty, R.string.reminder_empty_hint,
                R.string.reminder_add);
    }

    private static void assertEmptyActionReachable(Context context, int layout, int emptyId, int fabId,
            int icon, int title, int hint, int label) {
        View root = LayoutInflater.from(context).inflate(layout, null);
        EmptyStateView empty = root.findViewById(emptyId);
        View viewport = (View) empty.getParent();
        root.findViewById(fabId).setVisibility(View.GONE);
        viewport.setVisibility(View.VISIBLE);
        empty.setVisibility(View.VISIBLE);
        empty.setIcon(icon);
        empty.setTitle(context.getString(title));
        empty.setMessage(context.getString(hint));
        empty.setAction(label, () -> {});
        TextView action = empty.findViewById(R.id.emptyAction);

        measureBoard(root, 450);
        assertEmptyActionFits(action, context.getString(label));
        assertActionInsideViewport(viewport, action);

        measureBoard(root, 200);
        assertEmptyActionFits(action, context.getString(label));
        assertTrue("The compact empty state must scroll to its create button", viewport.canScrollVertically(1));
        viewport.scrollTo(0, empty.getHeight() - viewport.getHeight());
        assertTrue("The shorter viewport should have scrolled", viewport.getScrollY() > 0);
        assertActionInsideViewport(viewport, action);
    }

    private static void measureBoard(View root, int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 320, height);
    }

    private static void assertEmptyActionFits(TextView action, String label) {
        assertTrue("The create button must be enabled and clickable: " + label,
                action.getVisibility() == View.VISIBLE && action.isClickable() && action.isEnabled());
        assertTrue("The create button needs a 48dp target: " + label,
                action.getWidth() >= 48 && action.getHeight() >= 48);
        assertCompleteLabel(action, label);
    }

    private static void assertActionInsideViewport(View viewport, View action) {
        Rect actionBounds = new Rect(0, 0, action.getWidth(), action.getHeight());
        View child = action;
        while (child != viewport) {
            View parent = (View) child.getParent();
            actionBounds.offset(child.getLeft() - parent.getScrollX(), child.getTop() - parent.getScrollY());
            child = parent;
        }
        Rect viewportBounds = new Rect(0, 0, viewport.getWidth(), viewport.getHeight());
        assertTrue("The full create target must be reachable in the viewport",
                viewportBounds.contains(actionBounds));
    }

    private static void assertPollFooterFits(Context context) {
        FrameLayout slot = new FrameLayout(context);
        ViewGroup card = (ViewGroup) LayoutInflater.from(context).inflate(R.layout.item_poll, slot, false);
        slot.addView(card);
        View options = card.findViewById(R.id.pollOptions);
        TextView count = card.findViewById(R.id.pollVoterCount);
        TextView retract = card.findViewById(R.id.pollRetract);
        TextView vote = card.findViewById(R.id.pollVote);
        String countLabel = QuantityStrings.pollVoterCount(context.getResources(), 1);
        count.setText(countLabel);
        retract.setVisibility(View.VISIBLE);
        vote.setVisibility(View.VISIBLE);

        measurePollSlot(slot);

        assertPollCountFits(card, options, count, countLabel);
        assertPollActionFits(retract, context.getString(R.string.poll_retract));
        assertPollActionFits(vote, context.getString(R.string.poll_vote));
        Rect countBounds = boundsIn(card, count);
        Rect retractBounds = boundsIn(card, retract);
        Rect voteBounds = boundsIn(card, vote);
        assertTrue("Poll actions must sit below the full voter count",
                countBounds.bottom <= Math.min(retractBounds.top, voteBounds.top));
        assertTrue("Poll action targets must not overlap", !Rect.intersects(retractBounds, voteBounds));
        Rect cardBounds = new Rect(0, 0, card.getWidth(), card.getHeight());
        assertTrue("Poll actions must stay inside the card",
                cardBounds.contains(retractBounds) && cardBounds.contains(voteBounds));

        // PollAdapter hides both actions when the poll is closed.
        retract.setVisibility(View.GONE);
        vote.setVisibility(View.GONE);
        measurePollSlot(slot);
        assertPollCountFits(card, options, count, countLabel);
        View actionRow = (View) vote.getParent();
        assertEquals("An empty action row must no longer take up height", 0, actionRow.getHeight());
    }

    private static void measurePollSlot(FrameLayout slot) {
        slot.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        slot.layout(0, 0, 320, slot.getMeasuredHeight());
    }

    private static void assertPollCountFits(ViewGroup card, View options, TextView count, String countLabel) {
        Rect optionsBounds = boundsIn(card, options);
        Rect countBounds = boundsIn(card, count);
        assertTrue("The voter count must use the same horizontal space as the options",
                countBounds.left == optionsBounds.left && countBounds.right == optionsBounds.right
                        && countBounds.width() > 0);
        assertCompleteLabel(count, countLabel);
        assertTrue("The voter count needs at least one complete text line",
                count.getHeight() >= count.getLineHeight());
    }

    private static void assertPollActionFits(TextView action, String label) {
        assertEquals(View.VISIBLE, action.getVisibility());
        assertTrue("Poll action needs a 48dp target: " + label,
                action.getWidth() >= 48 && action.getHeight() >= 48);
        assertCompleteLabel(action, label);
    }

    private static void assertCompleteLabel(TextView view, String label) {
        assertEquals(label, view.getText().toString());
        Layout layout = view.getLayout();
        assertTrue("Label must have a text layout: " + label, layout != null && layout.getLineCount() > 0);
        int lastLine = layout.getLineCount() - 1;
        assertEquals("Label must render its final character: " + label, label.length(), layout.getLineEnd(lastLine));
        int width = view.getWidth() - view.getCompoundPaddingLeft() - view.getCompoundPaddingRight();
        for (int line = 0; line <= lastLine; line++) {
            assertEquals("Label is ellipsized: " + label, 0, layout.getEllipsisCount(line));
            assertTrue("Label is clipped horizontally: " + label, layout.getLineMax(line) <= width + 1);
        }
        int height = view.getHeight() - view.getCompoundPaddingTop() - view.getCompoundPaddingBottom();
        assertTrue("Label is clipped vertically: " + label, layout.getLineBottom(lastLine) <= height);
    }

    private static Rect boundsIn(ViewGroup parent, View view) {
        Rect bounds = new Rect(0, 0, view.getWidth(), view.getHeight());
        parent.offsetDescendantRectToMyCoords(view, bounds);
        return bounds;
    }

    private static void assertReminderEditorFits(Context context) {
        ViewGroup sheet = (ViewGroup) LayoutInflater.from(context).inflate(R.layout.sheet_reminder_editor, null);
        TextView heading = sheet.findViewById(R.id.reminderEditorTitle);
        TextView date = sheet.findViewById(R.id.reminderEditorDate);
        TextView time = sheet.findViewById(R.id.reminderEditorTime);
        TextView repeat = sheet.findViewById(R.id.reminderEditorRepeat);
        TextView save = sheet.findViewById(R.id.reminderEditorSave);

        Date sample = Date.from(Instant.parse("2026-12-30T12:00:00Z"));
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        String pattern = DateFormat.getBestDateTimePattern(locale, "yyyyMd");
        java.text.DateFormat dateFormat = new SimpleDateFormat(pattern, locale);
        dateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        java.text.DateFormat timeFormat = DateFormat.getTimeFormat(context);
        timeFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        String dateLabel = context.getString(R.string.reminder_date_field, dateFormat.format(sample));
        assertTrue("The compact date must keep all four digits of the year", dateLabel.contains("2026"));
        heading.setText(R.string.reminder_editor_new);
        date.setText(dateLabel);
        time.setText(context.getString(R.string.reminder_time_field, timeFormat.format(sample)));
        repeat.setText(context.getString(R.string.reminder_repeat_field,
                context.getString(R.string.reminder_repeat_none)));

        measureSheet(sheet);

        assertTrue("Date picker needs a 48dp target", date.getWidth() >= 48 && date.getHeight() >= 48);
        Layout dateLayout = date.getLayout();
        int lastLine = dateLayout.getLineCount() - 1;
        assertEquals("Date label must render its final character: " + dateLabel,
                dateLabel.length(), dateLayout.getLineEnd(lastLine));
        for (int line = 0; line <= lastLine; line++) {
            assertEquals("Date label is ellipsized: " + dateLabel, 0, dateLayout.getEllipsisCount(line));
        }
        int dateContentHeight = date.getHeight() - date.getCompoundPaddingTop() - date.getCompoundPaddingBottom();
        assertTrue("Date label is clipped vertically: " + dateLabel,
                dateLayout.getLineBottom(lastLine) <= dateContentHeight);

        assertActionFit(save);
        assertEquals(View.VISIBLE, save.getVisibility());
        assertTrue("Save must remain reachable after date layout", save.isEnabled() && save.isClickable());
        Rect saveBounds = new Rect(0, 0, save.getWidth(), save.getHeight());
        sheet.offsetDescendantRectToMyCoords(save, saveBounds);
        assertTrue("Save bounds must stay inside the sheet",
                new Rect(0, 0, sheet.getWidth(), sheet.getHeight()).contains(saveBounds));
    }

    private static void measureSheet(View sheet) {
        sheet.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.AT_MOST));
        sheet.layout(0, 0, 320, sheet.getMeasuredHeight());
    }

    private static void assertActionFit(TextView action) {
        String label = action.getText().toString();
        int labelSpace = action.getWidth() - action.getCompoundPaddingLeft() - action.getCompoundPaddingRight();
        assertTrue(label, !label.isEmpty() && action.getPaint().measureText(label) <= labelSpace);
        assertTrue(action.getHeight() >= 48);
        assertEquals(label, 1, action.getLineCount());
        assertEquals(label, 0, action.getLayout().getEllipsisCount(0));
    }
}
