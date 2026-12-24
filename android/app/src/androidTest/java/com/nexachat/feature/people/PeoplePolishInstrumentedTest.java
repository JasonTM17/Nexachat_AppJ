package com.nexachat.feature.people;

import static android.view.View.MeasureSpec.EXACTLY;
import static android.view.View.MeasureSpec.makeMeasureSpec;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.databinding.FragmentPeopleBinding;
import com.nexachat.feature.people.repository.FriendsRepository.Action;
import com.nexachat.feature.people.repository.FriendsRepository.Person;
import com.nexachat.feature.people.adapter.PeopleAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.feature.people.model.PeopleTab;
/** Runtime layout checks for the polished Friends screen at normal and 200% type. */
@RunWith(AndroidJUnit4.class)
public final class PeoplePolishInstrumentedTest {

    @Test
    public void filtersStayVisibleAndPrimaryActionFitsOnOneLine() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            for (String language : List.of("vi", "en")) {
                check(language, 360, 720, 640, 1f);
                check(language, 320, 640, 553, 2f);
                check(language, 640, 320, 233, 2f);
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get(20, TimeUnit.SECONDS);
    }

    private static void check(String language, int width, int height, int available, float scale) {
        Context app = ApplicationProvider.getApplicationContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocale(Locale.forLanguageTag(language));
        config.screenWidthDp = width;
        config.screenHeightDp = height;
        config.orientation = width > height
                ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        config.fontScale = scale;
        Context context = new ContextThemeWrapper(app.createConfigurationContext(config),
                R.style.Theme_NexaChat_Views);
        float density = context.getResources().getDisplayMetrics().density;
        FragmentPeopleBinding ui = FragmentPeopleBinding.inflate(LayoutInflater.from(context));
        ui.peopleSearchInput.setText("bao");
        ui.peopleSearchClear.setVisibility(View.VISIBLE);
        ui.peopleTabIncoming.setText(context.getString(R.string.people_tab_incoming_count, 2));
        ui.peopleSearchResults.setText(context.getResources().getQuantityString(
                R.plurals.people_search_results, 1, 1));
        ui.peopleSearchResults.setVisibility(View.VISIBLE);
        List<String> events = new ArrayList<>();
        PeopleAdapter adapter = new PeopleAdapter(new PeopleAdapter.Listener() {
            @Override public void onProfile(Person p) { events.add(p.userId()); }
            @Override public void onAction(Person p, Action action) { events.add("unexpected"); }
            @Override public void onMessage(Person p) { events.add("unexpected"); }
        });
        ui.peopleList.setLayoutManager(new LinearLayoutManager(context));
        ui.peopleList.setAdapter(adapter);
        adapter.submit(List.of(new Person("id-Bao", "Bảo", null)), PeopleTab.SUGGESTIONS, false);
        ViewGroup root = ui.getRoot();
        root.measure(makeMeasureSpec(Math.round(width * density), EXACTLY),
                makeMeasureSpec(Math.round(available * density), EXACTLY));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        String label = language + " " + width + "x" + height + " @" + scale;

        Rect filters = bounds(root, ui.peopleFilterScroll);
        Rect vp = bounds(root, ui.peopleList);
        assertTrue(label + " list too short: " + vp.height(), vp.height() >= Math.round(48 * density));
        assertTrue(label + " list overlaps filters", vp.top >= filters.bottom);
        assertTrue(label + " filters outside root: " + filters,
                filters.left >= 0 && filters.right <= root.getWidth() + 1);

        View[] chips = new View[] {
                ui.peopleTabSuggestions, ui.peopleTabIncoming,
                ui.peopleTabOutgoing, ui.peopleTabFriends
        };
        for (View chip : chips) {
            Rect c = bounds(root, chip);
            assertTrue(label + " chip hidden: " + chip.getId() + " " + c,
                    c.width() > 0 && c.height() >= Math.round(40 * density));
            assertTrue(label + " chip clipped: " + c,
                    c.left >= -1 && c.right <= root.getWidth() + 1);
            assertTrue(label + " chip below filter area: " + c, c.bottom <= filters.bottom + 1);
        }

        for (int id : new int[] {R.id.personIdentity, R.id.personPrimaryAction, R.id.personSecondaryAction}) {
            View target = ui.peopleList.findViewById(id);
            assertNotNull(label + " missing " + id, target);
            Rect hit = bounds(root, target);
            assertTrue(label + " " + id + " outside viewport: " + hit + " / " + vp, vp.contains(hit));
            assertTrue(label + " " + id + " too small: " + hit,
                    Math.min(hit.width(), hit.height()) >= Math.round(48 * density));
        }
        View primary = ui.peopleList.findViewById(R.id.personPrimaryAction);
        View secondary = ui.peopleList.findViewById(R.id.personSecondaryAction);
        assertEquals(label + " action heights differ", primary.getHeight(), secondary.getHeight());
        assertTrue(label + " primary button wrapped",
                ((android.widget.TextView) primary).getLayout().getLineCount() == 1);
        assertTrue(label + " secondary button wrapped",
                ((android.widget.TextView) secondary).getLayout().getLineCount() == 1);
        assertEquals(label + " badge hidden",
                View.VISIBLE, ui.peopleList.findViewById(R.id.personBadge).getVisibility());
        assertEquals(label + " new-friend tag should stay hidden for a suggestion",
                View.GONE, ui.peopleList.findViewById(R.id.personTag).getVisibility());
    }

    private static Rect bounds(ViewGroup root, View target) {
        Rect rect = new Rect(0, 0, target.getWidth(), target.getHeight());
        root.offsetDescendantRectToMyCoords(target, rect);
        return rect;
    }
}
