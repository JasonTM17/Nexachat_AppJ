package com.nexachat.feature.ask;

import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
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
import java.util.Locale;
import java.util.concurrent.FutureTask;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.ask.model.AskSuggestions;
@RunWith(AndroidJUnit4.class)
public final class AskLayoutInstrumentedTest {
    private static View measure(int layout, int visible, int width, int height, String language)
            throws Exception {
        FutureTask<View> task = new FutureTask<>(() -> measureOnMain(layout, visible, width, height, language));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        return task.get();
    }

    private static View measureOnMain(int layout, int visible, int width, int height, String language) {
        Context themed = themedContext(language);
        View root = LayoutInflater.from(themed).inflate(layout, new FrameLayout(themed), false);
        root.findViewById(visible).setVisibility(View.VISIBLE);
        applyFixtureContent(layout, themed, root);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,
                        height == 0 ? View.MeasureSpec.UNSPECIFIED : View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, root.getMeasuredHeight());
        return root;
    }

    private static Context themedContext(String language) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocale(Locale.forLanguageTag(language));
        config.fontScale = 2f;
        config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        return new ContextThemeWrapper(
                app.createConfigurationContext(config), R.style.Theme_NexaChat);
    }

    private static void applyFixtureContent(int layout, Context themed, View root) {
        if (layout == R.layout.item_ask_suggestion) {
            AskSuggestions.Suggestion starter = AskSuggestions.STARTERS.get(1);
            ((TextView) root.findViewById(R.id.suggestionTitle)).setText(starter.label());
            ((TextView) root.findViewById(R.id.suggestionExample)).setText(
                    themed.getString(starter.question(), themed.getString(starter.topic())));
        } else if (layout == R.layout.item_ask_citation) {
            ((TextView) root.findViewById(R.id.citationDetail)).setText("Alexandra Nguyen · 17:30");
            ((TextView) root.findViewById(R.id.citationSnippet)).setText(
                    "A long source message should still have a readable preview at double text size.");
        } else if (layout == R.layout.item_ask_bullet_row) {
            ((TextView) root.findViewById(R.id.askBulletText)).setText(
                    "A long bullet point that should wrap across multiple lines at double text size without clipping.");
        } else if (layout == R.layout.item_ask_answer_paragraph) {
            ((TextView) root.findViewById(R.id.askParagraphText)).setText(
                    "A long paragraph block that should wrap across multiple lines at double text size without clipping.");
        } else if (layout == R.layout.item_ask_chip) {
            ((TextView) root.findViewById(R.id.askChip)).setText(
                    "What else was mentioned about this decision?");
        } else if (layout == R.layout.item_ask_turn) {
            ((TextView) root.findViewById(R.id.askTurnQuestion)).setText(
                    "What did we decide about the release schedule and the rollout?");
            ((TextView) root.findViewById(R.id.askAnswer)).setText(
                    "The rollout starts on Friday after the final verification pass.");
        }
    }

    /**
     * Measures a turn item at the width it actually receives inside the Ask
     * sheet (window width minus the scroll container's horizontal padding),
     * using the same 2x-font sheet context.
     */
    private static View measureTurnInsideNarrowSheet(String language, int sheetWindowWidth)
            throws Exception {
        FutureTask<View> task = new FutureTask<>(() -> {
            Context themed = themedContext(language);
            View sheet = LayoutInflater.from(themed).inflate(
                    R.layout.bottom_sheet_ask_chat, new FrameLayout(themed), false);
            View scroll = sheet.findViewById(R.id.askContentScroll);
            int itemWidth = sheetWindowWidth - scroll.getPaddingLeft() - scroll.getPaddingRight();
            View item = LayoutInflater.from(themed).inflate(
                    R.layout.item_ask_turn, new FrameLayout(themed), false);
            item.findViewById(R.id.askTurnAnswerCard).setVisibility(View.VISIBLE);
            applyFixtureContent(R.layout.item_ask_turn, themed, item);
            item.measure(View.MeasureSpec.makeMeasureSpec(itemWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            item.layout(0, 0, itemWidth, item.getMeasuredHeight());
            return item;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        return task.get();
    }

    private static int offsetXIn(View child, View ancestor) {
        int x = 0;
        View current = child;
        while (current != null && current != ancestor) {
            x += current.getLeft();
            current = current.getParent() instanceof View parent ? parent : null;
        }
        return x;
    }

    @Test
    public void starterAndCitationKeepReadableLinesWithLargeText() throws Exception {
        for (String language : new String[]{"vi", "en"}) {
            View starter = measure(R.layout.item_ask_suggestion, R.id.suggestionExample, 288, 0, language);
            TextView example = starter.findViewById(R.id.suggestionExample);
            assertTrue(language, example.getLineCount() > 1 && example.getWidth() >= 160);
            assertTrue(language, starter.isClickable() && starter.getHeight() >= 48);
            View citation = measure(R.layout.item_ask_citation, R.id.citationSnippet, 288, 0, language);
            TextView snippet = citation.findViewById(R.id.citationSnippet);
            assertTrue(language, snippet.getLineCount() >= 2 && snippet.getWidth() >= 210);
            int last = snippet.getLineCount() - 1;
            assertTrue(language, snippet.getLayout().getEllipsisCount(last) == 0
                    && snippet.getLayout().getLineEnd(last) == snippet.length());
            assertTrue(language, snippet.getTop() >= citation.findViewById(R.id.citationDetail).getBottom());
        }
    }

    @Test
    public void answerActionsFitInsideNarrowSheetAtLargeType() throws Exception {
        for (String language : new String[]{"vi", "en"}) {
            // 288dp is the narrowest layout-test window; the sheet scroll adds
            // 16dp start/end padding, so the item itself is only 256dp wide.
            View turn = measureTurnInsideNarrowSheet(language, 288);
            View card = turn.findViewById(R.id.askTurnAnswerCard);
            ViewGroup cardContent = (ViewGroup) card;
            View content = cardContent.getChildAt(0);
            assertTrue(language + " item must be measured inside the sheet content width",
                    card.getWidth() > 0 && card.getWidth() <= 256);
            int contentStart = offsetXIn(content, card);
            int contentEnd = contentStart + content.getWidth();
            int innerStart = contentStart + content.getPaddingLeft();
            int innerEnd = contentEnd - content.getPaddingRight();
            assertTrue(language + " action rows must fit the card padding",
                    innerEnd - innerStart > 0 && innerStart >= 0);
            for (int id : new int[]{R.id.askCopyButton, R.id.askShareButton,
                    R.id.askRegenerateButton, R.id.askFeedbackUp, R.id.askFeedbackDown}) {
                View action = turn.findViewById(id);
                View row = (View) action.getParent();
                String label = action.getContentDescription().toString();
                assertTrue(label, !label.isBlank() && action.getWidth() >= 48 && action.getHeight() >= 48);
                assertTrue(label, action.getLeft() >= 0 && action.getRight() <= row.getWidth());
                int actionStart = offsetXIn(action, content);
                int actionEnd = actionStart + action.getWidth();
                assertTrue(label + " must stay inside the card padding: " + actionStart + ".." + actionEnd
                        + " vs " + innerStart + ".." + innerEnd,
                        actionStart >= innerStart && actionEnd <= innerEnd);
                int rowStart = offsetXIn(row, content);
                int rowEnd = rowStart + row.getWidth();
                assertTrue(label + " row overflows the card padding: " + rowStart + ".." + rowEnd
                        + " vs " + innerStart + ".." + innerEnd,
                        rowStart >= innerStart && rowEnd <= innerEnd);
            }
            View primary = turn.findViewById(R.id.askAnswerPrimaryActions);
            View feedback = turn.findViewById(R.id.askAnswerFeedbackActions);
            assertTrue(language + " / " + "actions wrap into two visible rows",
                    primary.getHeight() >= 48 && feedback.getHeight() >= 48
                            && primary.getBottom() <= feedback.getTop());
        }
    }

    @Test
    public void structuredAnswerBlocksAndChipsFitAtLargeType() throws Exception {
        for (String language : new String[]{"vi", "en"}) {
            View paragraph = measure(R.layout.item_ask_answer_paragraph,
                    R.id.askParagraphText, 288, 0, language);
            TextView paragraphText = paragraph.findViewById(R.id.askParagraphText);
            assertTrue(language, paragraphText.getLineCount() >= 2 && paragraphText.getWidth() >= 160);
            int paragraphLast = paragraphText.getLineCount() - 1;
            assertTrue(language, paragraphText.getLayout().getEllipsisCount(paragraphLast) == 0
                    && paragraphText.getLayout().getLineEnd(paragraphLast) == paragraphText.length());
            View bullet = measure(R.layout.item_ask_bullet_row,
                    R.id.askBulletText, 288, 0, language);
            TextView bulletText = bullet.findViewById(R.id.askBulletText);
            assertTrue(language, bulletText.getLineCount() >= 2 && bulletText.getWidth() >= 160);
            int bulletLast = bulletText.getLineCount() - 1;
            assertTrue(language, bulletText.getLayout().getEllipsisCount(bulletLast) == 0
                    && bulletText.getLayout().getLineEnd(bulletLast) == bulletText.length());
            View chip = measure(R.layout.item_ask_chip, R.id.askChip, 288, 0, language);
            assertTrue(language, chip.isClickable() && chip.getHeight() >= 48);
            assertTrue(language, chip.getWidth() > 0 && chip.getWidth() <= 288);
        }
    }

    @Test
    public void threadHeaderLeavesSpaceForAnswerAtLargeType() throws Exception {
        for (String language : new String[]{"vi", "en"}) {
            View sheet = measure(R.layout.bottom_sheet_ask_chat, R.id.askNewThread, 320, 480, language);
            View input = sheet.findViewById(R.id.askQuestionLayout);
            View row = (View) input.getParent();
            assertTrue(language, input.getTop() >= row.getPaddingTop() && input.getBottom() <= row.getHeight());
            TextView title = sheet.findViewById(R.id.askTitle);
            assertTrue(language, title.getWidth() >= 144 && title.getLineCount() <= 2);
            assertTrue(language, sheet.findViewById(R.id.askContentScroll).getHeight() >= 180);
        }
    }
}
