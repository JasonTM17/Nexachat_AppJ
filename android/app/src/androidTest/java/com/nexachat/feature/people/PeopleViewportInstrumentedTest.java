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
import com.nexachat.feature.people.model.PeopleSearch;
import com.nexachat.feature.people.model.PeopleTab;
@RunWith(AndroidJUnit4.class)
public final class PeopleViewportInstrumentedTest {
    @Test
    public void firstMatchAndBothActionsFitBelowFilters() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            for (String language : List.of("vi", "en")) {
                checkMatch(language, 640, 320, 233, 2f);
                checkMatch(language, 640, 320, 272, 2f);
                checkMatch(language, 720, 360, 284, 1f);
                checkMatch(language, 320, 640, 553, 2f);
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get(20, TimeUnit.SECONDS);
    }

    // 320dp minus two 24dp system bars and the 39dp reconnect banner leaves 233dp.
    private static void checkMatch(String language, int width, int height, int available, float scale) {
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
            @Override public void onAction(Person p, Action action) { events.add(p.userId() + action); }
            @Override public void onMessage(Person p) { events.add("unexpected"); }
        });
        ui.peopleList.setLayoutManager(new LinearLayoutManager(context));
        ui.peopleList.setAdapter(adapter);
        List<Person> matches = new ArrayList<>();
        for (String name : List.of("Huy", "Hà", "Bảo")) {
            if (PeopleSearch.matches(name, "bao")) matches.add(new Person("id-" + name, name, null));
        }
        assertEquals(1, matches.size());
        adapter.submit(matches, PeopleTab.SUGGESTIONS, false);
        ViewGroup root = ui.getRoot();
        root.measure(makeMeasureSpec(Math.round(width * density), EXACTLY),
                makeMeasureSpec(Math.round(available * density), EXACTLY));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());

        Rect viewport = bounds(root, ui.peopleList);
        assertTrue("Result viewport " + viewport, viewport.height() >= Math.round(48 * density));
        assertTrue(viewport.top >= bounds(root, ui.peopleFilterScroll).bottom);
        assertTrue(viewport.bottom <= root.getHeight());
        for (int id : new int[]{R.id.personIdentity, R.id.personPrimaryAction, R.id.personSecondaryAction}) {
            View target = ui.peopleList.findViewById(id);
            assertNotNull(target);
            Rect hit = bounds(root, target);
            assertTrue(hit + " outside " + viewport, viewport.contains(hit));
            assertTrue(Math.min(hit.width(), hit.height()) >= Math.round(48 * density));
            assertTrue(target.getContentDescription().toString().contains("Bảo"));
            assertTrue(target.performClick());
        }
        View primary = root.findViewById(R.id.personPrimaryAction);
        View secondary = root.findViewById(R.id.personSecondaryAction);
        assertEquals("Keep the two actions aligned when one label wraps",
                primary.getHeight(), secondary.getHeight());
        assertEquals(List.of("id-Bảo", "id-BảoREQUEST", "id-BảoHIDE"), events);
    }

    private static Rect bounds(ViewGroup root, View target) {
        Rect rect = new Rect(0, 0, target.getWidth(), target.getHeight());
        root.offsetDescendantRectToMyCoords(target, rect);
        return rect;
    }
}
