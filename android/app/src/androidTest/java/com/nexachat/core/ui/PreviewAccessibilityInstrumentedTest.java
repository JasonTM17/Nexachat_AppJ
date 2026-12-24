package com.nexachat.core.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.core.ui.components.SettingsRowView;
import com.nexachat.feature.chat.model.ChatInteractionsViews;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.core.ui.support.PreviewText;
/** Typography and navigation regressions at the narrow phone width. */
@RunWith(AndroidJUnit4.class)
public final class PreviewAccessibilityInstrumentedTest {
    private static final String LONG_TEXT = "Tài liệu họp nhóm cuối tuần tại thư viện. ".repeat(18);

    @Test
    public void scheduledPreviewsExpandAndRecycledRowsReset() {
        onPhone(context -> {
            View row = inflate(context, R.layout.item_scheduled_message);
            verifyToggle(row, PreviewText.SCHEDULED, R.id.scheduledBody, R.id.scheduledToggle);
            View draft = inflate(context, R.layout.sheet_schedule_send);
            verifyToggle(draft, PreviewText.DRAFT, R.id.scheduleSendBody, R.id.scheduleSendToggle);
        });
    }

    private static void verifyToggle(View row, PreviewText preview, int bodyId, int toggleId) {
        TextView body = row.findViewById(bodyId);
        TextView toggle = row.findViewById(toggleId);
        preview.bindExpandable(body, toggle, LONG_TEXT);
        layout(row);
        // Unattached views do not share the root view tree observer.
        body.getViewTreeObserver().dispatchOnPreDraw();
        layout(row);
        int lines = preview.lines(row.getResources().getConfiguration().fontScale);
        assertEquals(lines, body.getMaxLines());
        assertEquals(TextUtils.TruncateAt.END, body.getEllipsize());
        assertEquals(View.VISIBLE, toggle.getVisibility());
        assertTrue(toggle.getHeight() >= 48);
        toggle.performClick();
        layout(row);
        assertNull(body.getEllipsize());
        assertTrue(body.getLineCount() > lines);
        assertEquals(body.length(), body.getLayout().getLineEnd(body.getLineCount() - 1));
        assertEquals(row.getContext().getString(R.string.preview_show_less), toggle.getText().toString());
        toggle.performClick();
        layout(row);
        assertEquals(lines, body.getMaxLines());
        toggle.performClick();
        preview.bindExpandable(body, toggle, "OK");
        layout(row);
        body.getViewTreeObserver().dispatchOnPreDraw();
        layout(row);
        assertEquals(lines, body.getMaxLines());
        assertEquals(View.GONE, toggle.getVisibility());
    }

    @Test
    public void replyKeepsTwoLinesOfSpaceAndScrollsToLastLine() {
        onPhone(context -> {
            View row = inflate(context, R.layout.include_chat_reply_edit_banner);
            ChatInteractionsViews.bindReplyBanner(row, LONG_TEXT, () -> {});
            layout(row);
            TextView body = row.findViewById(R.id.replyPreview);
            assertNull(body.getEllipsize());
            assertEquals(LONG_TEXT, body.getText().toString());
            assertTrue(body.getHeight() < 3 * body.getLineHeight());
            assertTrue(body.getLineCount() > 3);
            KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN);
            for (int i = 0; i < body.getLineCount(); i++) {
                body.onKeyDown(down.getKeyCode(), down);
            }
            assertTrue(body.getScrollY() + body.getHeight() >= body.getLayout().getHeight());
            ChatInteractionsViews.bindReplyBanner(row, "OK", () -> {});
            layout(row);
            assertEquals(0, body.getScrollY());
            assertTrue(row.findViewById(R.id.cancelReplyEdit).getWidth() >= 48);
        });
    }

    @Test
    public void labelsWrapWithoutLosingTheLastWord() {
        onPhone(context -> {
            for (int[] item : new int[][] {
                    {R.layout.item_contact, R.id.name},
                    {R.layout.item_user_search, R.id.name},
                    {R.layout.item_user_search, R.id.subtitle},
                    {R.layout.item_group_member, R.id.memberName},
                    {R.layout.include_message_reply_quote, R.id.replyAuthor}
            }) {
                verifyLabel(inflate(context, item[0]), item[1]);
            }
            verifyLabel(new SettingsRowView(context), R.id.rowTitle);
        });
    }

    private static void verifyLabel(View row, int id) {
        TextView label = row.findViewById(id);
        label.setVisibility(View.VISIBLE);
        label.setText("Nguyễn Hoàng Minh Châu · Ban điều phối chương trình");
        layout(row);
        assertTrue(label.getLineCount() > 1);
        int last = label.getLineCount() - 1;
        assertEquals(0, label.getLayout().getEllipsisCount(last));
        assertEquals(label.length(), label.getLayout().getLineEnd(last));
        assertTrue(label.getHeight() >= label.getLayout().getHeight());
    }

    private static void onPhone(java.util.function.Consumer<Context> test) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            for (boolean large : new boolean[] {false, true}) {
                Configuration config = new Configuration(app.getResources().getConfiguration());
                config.setLocales(new LocaleList(large ? Locale.forLanguageTag("vi-VN") : Locale.US));
                config.fontScale = large ? 2f : 1f;
                config.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
                config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                        | (large ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
                test.accept(new ContextThemeWrapper(
                        app.createConfigurationContext(config), R.style.Theme_NexaChat_Views));
            }
        });
    }

    private static View inflate(Context context, int resource) {
        return LayoutInflater.from(context).inflate(resource, new FrameLayout(context), false);
    }

    private static void layout(View row) {
        for (int i = 0; i < 2; i++) {
            row.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            row.layout(0, 0, 320, row.getMeasuredHeight());
            row.getViewTreeObserver().dispatchOnPreDraw();
        }
    }
}
