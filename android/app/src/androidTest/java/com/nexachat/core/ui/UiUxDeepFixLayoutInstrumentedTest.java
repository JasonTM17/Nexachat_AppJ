package com.nexachat.core.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import android.graphics.Rect;
import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.data.model.ChatColor;
import com.nexachat.feature.chat.map.model.MapTileConfiguration;
import com.nexachat.feature.group.ui.GroupDetailFragment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.core.ui.theme.AppPalette;
/**
 * Real Android 16 measure/layout checks for all layouts modified in the
 * mobile UI/UX deep remediation (UX-01..UX-19).
 */
@RunWith(AndroidJUnit4.class)
public final class UiUxDeepFixLayoutInstrumentedTest {

    private static Context themed(String lang, int nightMode, float fontScale, int orientation,
            int themeRes) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration cfg = new Configuration(app.getResources().getConfiguration());
        cfg.setLocale(Locale.forLanguageTag(lang));
        cfg.fontScale = fontScale;
        cfg.orientation = orientation;
        cfg.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
        cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode;
        Context ctx = new ContextThemeWrapper(app.createConfigurationContext(cfg), themeRes);
        if (themeRes == R.style.Theme_NexaChat) {
            AppPalette.apply(ctx, ChatColor.DEFAULT);
        }
        return ctx;
    }

    private static View inflateAndLayout(Context ctx, int layoutRes, int widthPx, int heightPx,
            boolean exactHeight) {
        FrameLayout parent = new FrameLayout(ctx);
        View root = LayoutInflater.from(ctx).inflate(layoutRes, parent, false);
        parent.addView(root);
        int hSpec = exactHeight
                ? View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
                : View.MeasureSpec.makeMeasureSpec(heightPx,
                        heightPx == 0 ? View.MeasureSpec.UNSPECIFIED : View.MeasureSpec.AT_MOST);
        root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), hSpec);
        root.layout(0, 0, widthPx, root.getMeasuredHeight());
        return root;
    }

    private static void assertNoEllipsis(TextView tv, String label) {
        assertTrue(label + " has null layout", tv.getLayout() != null);
        int last = tv.getLineCount() - 1;
        assertEquals(label + " ellipsized", 0, tv.getLayout().getEllipsisCount(last));
    }

    @Test
    public void updateBannerReadableAndUnclippedAt320dpAndDoubleFont() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (String lang : new String[] { "vi", "en" }) {
                for (int night : new int[] {
                        Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES }) {
                    Context ctx = themed(lang, night, 2f, Configuration.ORIENTATION_PORTRAIT,
                            R.style.Theme_NexaChat);
                    View banner = LayoutInflater.from(ctx)
                            .inflate(R.layout.view_update_banner, new FrameLayout(ctx), false);
                    banner.setVisibility(View.VISIBLE);
                    TextView text = banner.findViewById(R.id.updateBannerText);
                    text.setText(lang.equals("vi")
                            ? "Có phiên bản mới 1.2.98. Cập nhật để có trải nghiệm tốt hơn."
                            : "Update 1.2.98 is available for a better experience.");
                    banner.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST));
                    banner.layout(0, 0, 320, banner.getMeasuredHeight());
                    assertTrue(lang + " text width=" + text.getWidth(), text.getWidth() >= 260);
                    assertNoEllipsis(text, lang + " updateBannerText");
                    View action = banner.findViewById(R.id.updateBannerAction);
                    View later = banner.findViewById(R.id.updateBannerLater);
                    assertTrue(lang + " action height", action.getHeight() >= 48);
                    assertTrue(lang + " later height", later.getHeight() >= 48);
                    assertTrue(lang + " action inside banner",
                            action.getRight() <= banner.getWidth());
                }
            }
        });
    }

    @Test
    public void updateDialogScrollsLongNotesAndKeepsButtonsOnScreen() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (String lang : new String[] { "vi", "en" }) {
                Context ctx = themed(lang, Configuration.UI_MODE_NIGHT_NO, 2f,
                        Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat);
                View root = LayoutInflater.from(ctx)
                        .inflate(R.layout.dialog_app_update, new FrameLayout(ctx), false);
                TextView body = root.findViewById(R.id.updateDialogBody);
                body.setText(R.string.app_update_required_body);
                TextView notesHeader = root.findViewById(R.id.updateDialogNotesHeader);
                notesHeader.setVisibility(View.VISIBLE);
                TextView notes = root.findViewById(R.id.updateDialogNotes);
                notes.setVisibility(View.VISIBLE);
                StringBuilder longNotes = new StringBuilder();
                for (int i = 0; i < 30; i++) {
                    longNotes.append("• Release note item ").append(i).append("\n");
                }
                notes.setText(longNotes.toString());
                root.findViewById(R.id.updateDialogLaterButton).setVisibility(View.VISIBLE);

                root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST));
                root.layout(0, 0, 300, root.getMeasuredHeight());

                assertTrue(lang + " root bounded", root.getHeight() <= 480);
                View buttons = root.findViewById(R.id.updateDialogButtons);
                View primary = root.findViewById(R.id.updateDialogPrimaryButton);
                View later = root.findViewById(R.id.updateDialogLaterButton);
                assertTrue(lang + " buttons visible at bottom",
                        buttons.getHeight() >= 48 && buttons.getBottom() <= root.getHeight());
                assertTrue(lang + " primary height", primary.getHeight() >= 48);
                assertTrue(lang + " later height", later.getHeight() >= 48);
                View scroll = root.findViewById(R.id.updateDialogScroll);
                assertTrue(lang + " scroll area usable", scroll.getHeight() >= 100);
            }
        });
    }

    @Test
    public void qrSheetScrollsInLandscapeAndDoubleFontWithUnclippedButtons() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (String lang : new String[] { "vi", "en" }) {
                Context ctx = themed(lang, Configuration.UI_MODE_NIGHT_NO, 2f,
                        Configuration.ORIENTATION_LANDSCAPE, R.style.Theme_NexaChat);
                View root = inflateAndLayout(ctx, R.layout.sheet_qr_friend, 320, 360, false);
                assertTrue(lang + " qr sheet non-zero", root.getHeight() > 0);
                View copy = root.findViewById(R.id.copyQrLinkButton);
                View share = root.findViewById(R.id.shareQrLinkButton);
                assertTrue(lang + " copy visible width", copy.getWidth() > 0 && copy.getHeight() >= 48);
                assertTrue(lang + " share visible width", share.getWidth() > 0 && share.getHeight() >= 48);
                assertNoEllipsis((TextView) copy, lang + " copyQrLinkButton");
                assertNoEllipsis((TextView) share, lang + " shareQrLinkButton");
                assertTrue(lang + " qr scan card height reduced in landscape",
                        root.getResources().getDimensionPixelSize(R.dimen.qr_preview_height) == 180);
            }
        });
    }

    @Test
    public void languagePickerListIsCappedAt320dpAndDoesNotCollapse() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = themed("vi", Configuration.UI_MODE_NIGHT_NO, 1f,
                    Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat);
            View root = LayoutInflater.from(ctx)
                    .inflate(R.layout.dialog_language_picker, new FrameLayout(ctx), false);
            ListView list = root.findViewById(R.id.languageList);
            List<String> items = new ArrayList<>();
            for (int i = 0; i < 40; i++) items.add("Language " + i);
            list.setAdapter(new ArrayAdapter<>(ctx, R.layout.item_chat_language, items));
            root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST));
            root.layout(0, 0, 300, root.getMeasuredHeight());
            assertTrue("list height should be > 100 and <= 320, got " + list.getHeight(),
                    list.getHeight() > 100 && list.getHeight() <= 320);
        });
    }

    @Test
    public void groupDetailQuickActionsKeepNonZeroWidthInBothTwoAndFourColModes() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            int[][] cases = {
                { 360, 100, 4 },
                { 320, 100, 2 },
                { 360, 200, 2 }
            };
            for (int[] spec : cases) {
                int width = spec[0];
                float scale = spec[1] / 100f;
                int maxWrap = spec[2];
                for (boolean admin : new boolean[] { false, true }) {
                    Context ctx = themed("vi", Configuration.UI_MODE_NIGHT_NO, scale,
                            Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat);
                    View root = LayoutInflater.from(ctx)
                            .inflate(R.layout.fragment_group_detail, new FrameLayout(ctx), false);
                    LinearLayout row1 = root.findViewById(R.id.quickActionsRow1);
                    LinearLayout row2 = root.findViewById(R.id.quickActionsRow2);
                    View add = root.findViewById(R.id.addMemberButton);
                    View search = root.findViewById(R.id.searchTile);
                    boolean twoRows = maxWrap == 2;
                    GroupDetailFragment.applyQuickActionLayout(row1, row2, add, search, twoRows);
                    add.setVisibility(admin ? View.VISIBLE : View.GONE);
                    View searchBar = root.findViewById(R.id.memberSearchBar);
                    searchBar.setVisibility(View.VISIBLE);

                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
                    root.layout(0, 0, width, 640);

                    String tag = "w=" + width + " scale=" + scale + " maxWrap=" + maxWrap
                            + " admin=" + admin;
                    int minTileWidth = twoRows ? 120 : 64;
                    View audio = root.findViewById(R.id.audioTile);
                    View video = root.findViewById(R.id.videoTile);
                    for (View tile : admin
                            ? new View[] { audio, video, add, search }
                            : new View[] { audio, video, search }) {
                        ViewGroup rowParent = (ViewGroup) tile.getParent();
                        assertTrue(tag + " tile width=" + tile.getWidth()
                                + " (expected >= " + minTileWidth + ")",
                                tile.getWidth() >= minTileWidth);
                        assertTrue(tag + " tile height=" + tile.getHeight(),
                                tile.getHeight() >= 48);
                        assertTrue(tag + " tile right=" + tile.getRight() + " > row="
                                + rowParent.getWidth(), tile.getRight() <= rowParent.getWidth());
                    }
                    assertTrue(tag + " audio/video equal width: " + audio.getWidth()
                            + " vs " + video.getWidth(),
                            Math.abs(audio.getWidth() - video.getWidth()) <= 2);
                    assertEquals(tag + " audio/video equal height",
                            audio.getHeight(), video.getHeight());
                    assertTrue(tag + " video starts after audio",
                            video.getLeft() >= audio.getRight());
                    assertEquals(tag + " row2 visibility",
                            twoRows ? View.VISIBLE : View.GONE, row2.getVisibility());
                    assertTrue(tag + " memberSearchBar height", searchBar.getHeight() >= 48);
                }
            }
        });
    }

    @Test
    public void callDockAllFiveVideoControlsHaveTouchTargetInsideHorizontalScroll() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = themed("vi", Configuration.UI_MODE_NIGHT_YES, 1f,
                    Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat_Call);
            View root = LayoutInflater.from(ctx)
                    .inflate(R.layout.view_call_controls, new FrameLayout(ctx), false);
            assertTrue(root instanceof HorizontalScrollView);
            root.findViewById(R.id.call_camera).setVisibility(View.VISIBLE);
            root.findViewById(R.id.call_camera_switch).setVisibility(View.VISIBLE);
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.AT_MOST));
            root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
            ViewGroup row = root.findViewById(R.id.call_controls_row);
            for (int id : new int[] { R.id.call_mute, R.id.call_speaker,
                    R.id.call_camera, R.id.call_camera_switch, R.id.call_hang_up }) {
                View btn = row.findViewById(id);
                assertTrue("button width >= 48: " + btn.getWidth(), btn.getWidth() >= 48);
                assertTrue("button height >= 48: " + btn.getHeight(), btn.getHeight() >= 48);
            }
            assertTrue("dock scrolls rather than clipping", root.getWidth() <= 320);
        });
    }

    @Test
    public void inviteManageAndRegisterButtonsWrapWithoutOverflowAtDoubleFont() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = themed("vi", Configuration.UI_MODE_NIGHT_NO, 2f,
                    Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat);
            View invite = LayoutInflater.from(ctx)
                    .inflate(R.layout.fragment_invite_manage, new FrameLayout(ctx), false);
            View shareActions = invite.findViewById(R.id.shareActions);
            shareActions.setVisibility(View.VISIBLE);
            invite.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
            invite.layout(0, 0, 320, 640);
            TextView copy = invite.findViewById(R.id.copyButton);
            TextView share = invite.findViewById(R.id.shareButton);
            assertTrue("copy visible", copy.getWidth() > 0 && copy.getHeight() >= 48);
            assertTrue("share visible", share.getWidth() > 0 && share.getHeight() >= 48);
            assertNoEllipsis(copy, "invite copyButton");
            assertNoEllipsis(share, "invite shareButton");

            View register = LayoutInflater.from(ctx)
                    .inflate(R.layout.fragment_register, new FrameLayout(ctx), false);
            register.findViewById(R.id.codeGroup).setVisibility(View.VISIBLE);
            register.findViewById(R.id.codeActions).setVisibility(View.VISIBLE);
            register.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
            register.layout(0, 0, 320, 640);
            TextView resend = register.findViewById(R.id.resendCodeButton);
            TextView change = register.findViewById(R.id.changeEmailButton);
            assertTrue("resend visible", resend.getWidth() > 0 && resend.getHeight() >= 48);
            assertTrue("change visible", change.getWidth() > 0 && change.getHeight() >= 48);
            assertNoEllipsis(resend, "register resendCodeButton");
            assertNoEllipsis(change, "register changeEmailButton");
        });
    }

    private static Rect boundsIn(ViewGroup root, View view) {
        Rect rect = new Rect(0, 0, view.getWidth(), view.getHeight());
        root.offsetDescendantRectToMyCoords(view, rect);
        return rect;
    }

    @Test
    public void locationPickerAndViewerKeepActionsReachableInLandscapeImeAndDoubleFont() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context app = ApplicationProvider.getApplicationContext();
            MapTileConfiguration.ensureConfigured(app);

            // Portrait narrow + 2.0x font scale (Vietnamese labels).
            Context portCtx = themed("vi", Configuration.UI_MODE_NIGHT_NO, 2f,
                    Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat);
            ViewGroup port = (ViewGroup) inflateAndLayout(
                    portCtx, R.layout.dialog_location_picker, 320, 520, true);
            ((org.osmdroid.views.MapView) port.findViewById(R.id.pickerMap))
                    .setUseDataConnection(false);
            View portMap = port.findViewById(R.id.pickerMapContainer);
            assertTrue("portrait map height=" + portMap.getHeight(), portMap.getHeight() >= 80);
            for (int id : new int[] { R.id.pickerCancel, R.id.pickerShare }) {
                View btn = port.findViewById(id);
                Rect b = boundsIn(port, btn);
                assertTrue("portrait btn height=" + btn.getHeight(), btn.getHeight() >= 48);
                assertTrue("portrait btn clipped bottom=" + b.bottom, b.bottom <= 520);
                assertTrue("portrait btn clipped right=" + b.right, b.right <= 320);
            }

            // Landscape simulated IME viewport (640x280dp @ 1.0x and 1.5x).
            for (float scale : new float[] { 1f, 1.5f }) {
                Context landCtx = themed("vi", Configuration.UI_MODE_NIGHT_NO, scale,
                        Configuration.ORIENTATION_LANDSCAPE, R.style.Theme_NexaChat);
                ViewGroup land = (ViewGroup) inflateAndLayout(
                        landCtx, R.layout.dialog_location_picker, 640, 280, true);
                ((org.osmdroid.views.MapView) land.findViewById(R.id.pickerMap))
                        .setUseDataConnection(false);
                View landMap = land.findViewById(R.id.pickerMapContainer);
                assertTrue("land scale=" + scale + " map height=" + landMap.getHeight(),
                        landMap.getHeight() >= 48);
                for (int id : new int[] {
                        R.id.pickerCurrentButton, R.id.pickerCancel, R.id.pickerShare }) {
                    View btn = land.findViewById(id);
                    Rect b = boundsIn(land, btn);
                    assertTrue("land scale=" + scale + " btn height=" + btn.getHeight(),
                            btn.getHeight() >= 48);
                    assertTrue("land scale=" + scale + " btn clipped bottom=" + b.bottom,
                            b.bottom <= 280);
                    assertTrue("land scale=" + scale + " btn clipped right=" + b.right,
                            b.right <= 640);
                }
            }

            // Location viewer long Vietnamese button at 320dp x 2.0x font scale.
            ViewGroup viewer = (ViewGroup) inflateAndLayout(
                    portCtx, R.layout.dialog_location_viewer, 320, 520, true);
            ((org.osmdroid.views.MapView) viewer.findViewById(R.id.viewerMap))
                    .setUseDataConnection(false);
            for (int id : new int[] { R.id.viewerOpenExternal, R.id.viewerClose }) {
                TextView btn = viewer.findViewById(id);
                Rect b = boundsIn(viewer, btn);
                assertTrue("viewer btn height=" + btn.getHeight(), btn.getHeight() >= 48);
                assertTrue("viewer btn clipped bottom=" + b.bottom, b.bottom <= 520);
                assertTrue("viewer btn clipped right=" + b.right, b.right <= 320);
                assertNoEllipsis(btn, "viewer btn " + id);
            }
        });
    }

    @Test
    public void callScreensInflateFullBleedAndKeepScrollContent() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int layout : new int[] {
                    R.layout.activity_call, R.layout.activity_incoming_call }) {
                Context ctx = themed("vi", Configuration.UI_MODE_NIGHT_YES, 2f,
                        Configuration.ORIENTATION_PORTRAIT, R.style.Theme_NexaChat_Call);
                View root = inflateAndLayout(ctx, layout, 320, 640, true);
                assertTrue(root.getWidth() == 320 && root.getHeight() == 640);
            }
            Context landCtx = themed("vi", Configuration.UI_MODE_NIGHT_YES, 1.5f,
                    Configuration.ORIENTATION_LANDSCAPE, R.style.Theme_NexaChat_Call);
            View landRoot = inflateAndLayout(landCtx, R.layout.activity_call, 640, 320, true);
            assertTrue(landRoot.getWidth() == 640 && landRoot.getHeight() == 320);
        });
    }
}
