package com.nexachat.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import com.nexachat.feature.chat.model.ChatInteractionsViews;
public final class PinnedPreviewInstrumentedTest {
    @Test
    public void fullMessageScrollsAndTapStillJumpsAtDoubleFontSize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            Configuration cfg = new Configuration(app.getResources().getConfiguration());
            cfg.fontScale = 2f;
            cfg.densityDpi = 160;
            Context context = new ContextThemeWrapper(app.createConfigurationContext(cfg),
                    R.style.Theme_NexaChat_Views);
            View root = LayoutInflater.from(context).inflate(R.layout.include_chat_pinned_banner, null);
            TextView text = root.findViewById(R.id.pinnedText);
            View viewport = root.findViewById(R.id.pinnedViewport);
            AtomicInteger jumps = new AtomicInteger();
            String message = "Đọc hết nội dung tin ghim. ".repeat(14);
            ChatInteractionsViews.bindPinnedBanner(root, message, 0, 3, jumps::incrementAndGet);
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            root.layout(0, 0, 320, root.getMeasuredHeight());
            assertTrue(root.getContentDescription().toString().contains(message));
            assertTrue(text.getLineCount() > 2);
            assertTrue(viewport.getHeight() <= 3 * text.getLineHeight());
            assertTrue(viewport.canScrollVertically(1));
            viewport.scrollTo(0, text.getHeight());
            assertFalse(viewport.canScrollVertically(1));
            assertEquals(text.getHeight(), viewport.getScrollY() + viewport.getHeight());
            assertTrue(text.performClick());
            assertEquals(1, jumps.get());
            ChatInteractionsViews.bindPinnedBanner(root, "Next", 1, 3, jumps::incrementAndGet);
            assertEquals(0, viewport.getScrollY());
        });
    }
}
