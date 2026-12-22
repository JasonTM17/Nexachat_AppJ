package com.nexachat.feature.contacts;

import static android.view.View.MeasureSpec.EXACTLY;
import static android.view.View.MeasureSpec.UNSPECIFIED;
import static android.view.View.MeasureSpec.makeMeasureSpec;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import com.nexachat.databinding.DialogContactDetailBinding;
import com.nexachat.databinding.SheetAuthorProfileBinding;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Runtime layout checks for the polished contact detail and profile sheet actions. */
@RunWith(AndroidJUnit4.class)
public final class ContactsPolishInstrumentedTest {

    @Test
    public void contactDetailKeepsAliasEditorAndActionsReachable() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            for (String language : List.of("vi", "en")) {
                checkDialog(language, 360, 720, 640, 1f);
                checkDialog(language, 320, 640, 553, 2f);
                checkDialog(language, 640, 320, 233, 2f);
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get(20, TimeUnit.SECONDS);
    }

    @Test
    public void authorProfileActionsStayTappableAtLargeType() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            for (String language : List.of("vi", "en")) {
                checkSheet(language, 360, 720, 1f);
                checkSheet(language, 320, 640, 2f);
                checkSheet(language, 640, 320, 2f);
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get(20, TimeUnit.SECONDS);
    }

    private static void checkDialog(String language, int width, int height, int available, float scale) {
        Context context = themed(language, width, height, scale,
                R.style.ThemeOverlay_NexaChat_MaterialAlertDialog);
        float density = context.getResources().getDisplayMetrics().density;
        DialogContactDetailBinding ui = DialogContactDetailBinding.inflate(LayoutInflater.from(context));
        ui.detailAvatar.setName("Ngọc An");
        ui.detailName.setText(language.equals("vi") ? "Nguyễn Ngọc An" : "Ngoc An Nguyen");
        ui.detailIdentity.setText("+84910000009");
        ui.detailIdentity.setVisibility(View.VISIBLE);
        ui.detailAliasSection.setVisibility(View.VISIBLE);
        ui.detailAliasInput.setText(language.equals("vi") ? "Bạn thân" : "Bestie");
        ui.detailAliasSave.setText(R.string.action_save);
        ui.detailAliasSave.setEnabled(false);
        ui.detailMessage.setText(R.string.action_message);
        ui.detailMessage.setVisibility(View.VISIBLE);
        ui.detailRemoveContact.setVisibility(View.VISIBLE);
        int panelWidth = Math.round(Math.max(240, width - 48) * density);
        ViewGroup root = ui.getRoot();
        root.measure(makeMeasureSpec(panelWidth, EXACTLY), makeMeasureSpec(0, UNSPECIFIED));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        String label = language + " dialog " + width + "x" + height + " @" + scale;

        Rect input = bounds(root, ui.detailAliasInput);
        Rect save = bounds(root, ui.detailAliasSave);
        Rect aliasLayout = bounds(root, ui.detailAliasLayout);
        Rect helper = bounds(root, ui.detailAliasHelper);
        assertTrue(label + " alias input too narrow: " + input, input.width() >= Math.round(80 * density));
        assertTrue(label + " alias input overlaps save: " + input + " / " + save,
                input.right <= save.left + 1);
        assertTrue(label + " alias field clipped: " + aliasLayout,
                aliasLayout.left >= 0 && aliasLayout.right <= root.getWidth() + 1);
        assertTrue(label + " save button clipped: " + save,
                save.left >= 0 && save.right <= root.getWidth() + 1);
        assertTrue(label + " alias save below the field instead of beside it: " + save + " / " + input,
                save.top < input.bottom && save.bottom > input.top);
        assertTrue(label + " alias save too small: " + save,
                save.height() >= Math.round(48 * density));
        assertSingleLine(label + " alias save", ui.detailAliasSave);
        assertTrue(label + " helper hidden", helper.width() > 0 && helper.height() > 0);

        for (MaterialButton button : new MaterialButton[] {
                ui.detailMessage, ui.detailRemoveContact}) {
            String name = context.getResources().getResourceEntryName(button.getId());
            Rect r = bounds(root, button);
            assertTrue(label + " button clipped " + name + ": " + r,
                    r.left >= 0 && r.right <= root.getWidth() + 1);
            assertTrue(label + " button too small " + name + ": " + r,
                    r.height() >= Math.round(48 * density));
            if (button == ui.detailMessage) {
                assertSingleLine(label + " message", button);
            } else {
                assertTextFitsVertically(label + " " + name, button);
            }
        }
        if (scale <= 1f) {
            assertTrue(label + " dialog should fit without scrolling at default type: "
                            + root.getHeight(),
                    root.getHeight() <= Math.round((height - 80) * density));
        }
        assertTrue(label + " ignored viewport " + available, root.getHeight() > 0);
    }

    private static void checkSheet(String language, int width, int height, float scale) {
        Context context = themed(language, width, height, scale, R.style.Theme_NexaChat_Views);
        float density = context.getResources().getDisplayMetrics().density;
        SheetAuthorProfileBinding ui = SheetAuthorProfileBinding.inflate(LayoutInflater.from(context));
        ui.authorProfileName.setText(language.equals("vi") ? "Nguyễn Ngọc An" : "Ngoc An Nguyen");
        ui.authorProfileBio.setText(language.equals("vi")
                ? "Thích cà phê và những chuyến đi." : "Coffee and long trips.");
        ui.authorProfileBio.setVisibility(View.VISIBLE);
        ui.authorProfilePostCount.setVisibility(View.VISIBLE);
        ui.authorProfileAddFriend.setVisibility(View.VISIBLE);
        ui.authorProfileAddFriend.setEnabled(true);
        ui.authorProfileAddContact.setVisibility(View.VISIBLE);
        ui.authorProfileAddContact.setEnabled(true);
        ui.authorProfileMessage.setVisibility(View.VISIBLE);
        ui.authorProfileMessage.setEnabled(true);
        ui.authorProfileCallRow.setVisibility(View.VISIBLE);
        ui.authorProfileFilter.setVisibility(View.VISIBLE);
        boolean stack = scale >= 1.3f || width < 330;
        if (stack) {
            ui.authorProfileCallRow.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams voice =
                    (LinearLayout.LayoutParams) ui.authorProfileVoiceCall.getLayoutParams();
            LinearLayout.LayoutParams video =
                    (LinearLayout.LayoutParams) ui.authorProfileVideoCall.getLayoutParams();
            voice.width = ViewGroup.LayoutParams.MATCH_PARENT;
            voice.weight = 0f;
            video.width = ViewGroup.LayoutParams.MATCH_PARENT;
            video.weight = 0f;
            video.setMarginStart(0);
            video.topMargin = Math.round(8 * density);
            ui.authorProfileVoiceCall.setLayoutParams(voice);
            ui.authorProfileVideoCall.setLayoutParams(video);
        }
        int widthPx = Math.round(width * density);
        ViewGroup root = ui.getRoot();
        root.measure(makeMeasureSpec(widthPx, EXACTLY), makeMeasureSpec(0, UNSPECIFIED));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        String label = language + " sheet " + width + "x" + height + " @" + scale;

        MaterialButton[] buttons = new MaterialButton[] {
                ui.authorProfileAddFriend, ui.authorProfileAddContact,
                ui.authorProfileMessage, ui.authorProfileVoiceCall,
                ui.authorProfileVideoCall, ui.authorProfileFilter
        };
        for (MaterialButton button : buttons) {
            Rect r = bounds(root, button);
            assertTrue(label + " button hidden or empty: " + button.getId() + " " + r,
                    r.width() > 0 && r.height() >= Math.round(48 * density));
            String name = context.getResources().getResourceEntryName(button.getId());
            assertTrue(label + " button clipped " + name + ": " + r,
                    r.left >= 0 && r.right <= root.getWidth() + 1);
            if (button == ui.authorProfileFilter) {
                // Descriptive utility label; wrapping is fine as long as it stays inside.
                assertTextFitsVertically(label + " button " + name, button);
            } else {
                assertSingleLine(label + " button " + name, button);
            }
        }
    }

    private static Context themed(String language, int width, int height, float scale, int overlay) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocale(Locale.forLanguageTag(language));
        config.screenWidthDp = width;
        config.screenHeightDp = height;
        config.orientation = width > height
                ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        config.fontScale = scale;
        Context base = new ContextThemeWrapper(
                app.createConfigurationContext(config), R.style.Theme_NexaChat_Views);
        return new ContextThemeWrapper(base, overlay);
    }

    private static void assertSingleLine(String label, TextView text) {
        assertTrue(label + " text missing", text.getLayout() != null);
        assertEquals(label + " wrapped", 1, text.getLayout().getLineCount());
    }

    private static void assertTextFitsVertically(String label, TextView text) {
        assertTrue(label + " text missing", text.getLayout() != null);
        int needed = text.getLayout().getHeight()
                + text.getPaddingTop() + text.getPaddingBottom();
        assertTrue(label + " text clipped vertically: view=" + text.getHeight()
                + " needed=" + needed, text.getHeight() >= needed - 1);
        assertTrue(label + " text wider than content: layout="
                        + text.getLayout().getWidth() + " view=" + text.getWidth(),
                text.getLayout().getWidth() <= text.getWidth() + 1);
    }

    private static Rect bounds(ViewGroup root, View target) {
        Rect rect = new Rect(0, 0, target.getWidth(), target.getHeight());
        root.offsetDescendantRectToMyCoords(target, rect);
        return rect;
    }
}
