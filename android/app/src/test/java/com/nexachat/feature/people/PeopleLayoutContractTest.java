package com.nexachat.feature.people;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Static layout, navigation, and layering contracts for the People parity screen. */
public final class PeopleLayoutContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test
    public void peopleScreenUsesSharedSearchChipsAndStateSurfaces() throws Exception {
        Document doc = parse("layout/fragment_people.xml");
        Element toolbar = findById(doc, "peopleToolbar");
        assertEquals("@string/people_title", attr(toolbar, APP, "title"));
        assertEquals("@string/cd_back", attr(toolbar, APP, "navigationContentDescription"));

        Element searchBar = findById(doc, "peopleSearchBar");
        assertEquals("@drawable/bg_search_pill", attr(searchBar, ANDROID, "background"));
        assertEquals("@dimen/min_touch_target", attr(searchBar, ANDROID, "minHeight"));
        Element input = findById(doc, "peopleSearchInput");
        assertEquals("@string/people_search_hint", attr(input, ANDROID, "hint"));
        assertEquals("100", attr(input, ANDROID, "maxLength"));
        Element clear = findById(doc, "peopleSearchClear");
        assertEquals("@string/cd_clear_search", attr(clear, ANDROID, "contentDescription"));
        assertEquals("@dimen/min_touch_target", attr(clear, ANDROID, "layout_width"));
        assertEquals("@dimen/min_touch_target", attr(clear, ANDROID, "layout_height"));

        Element scroll = findById(doc, "peopleFilterScroll");
        assertEquals("@string/cd_people_filters", attr(scroll, ANDROID, "contentDescription"));
        Element chips = findById(doc, "peopleFilterChips");
        assertEquals("true", attr(chips, APP, "singleSelection"));
        assertEquals("true", attr(chips, APP, "selectionRequired"));
        for (String id : new String[] {
                "peopleTabSuggestions", "peopleTabIncoming", "peopleTabOutgoing", "peopleTabFriends"}) {
            Element chip = findById(doc, id);
            assertEquals("com.google.android.material.chip.Chip", chip.getTagName());
            assertEquals("@style/Widget.NexaChat.Chip.PeopleFilter", attr(chip, "style"));
        }

        findById(doc, "peopleRefresh");
        findById(doc, "peopleList");
        findById(doc, "peopleLoading");
        findById(doc, "peopleError");
        findById(doc, "peopleEmpty");
        Element results = findById(doc, "peopleSearchResults");
        assertEquals("polite", attr(results, ANDROID, "accessibilityLiveRegion"));
    }

    @Test
    public void personRowHasOneIdentityTargetAndTwoTouchSizedActionsWithoutPrivateData() throws Exception {
        Document doc = parse("layout/item_person.xml");
        Element identity = findById(doc, "personIdentity");
        assertEquals("true", attr(identity, ANDROID, "clickable"));
        assertEquals("true", attr(identity, ANDROID, "focusable"));
        assertEquals("@dimen/min_touch_target", attr(identity, ANDROID, "minHeight"));
        assertEquals("no", attr(findById(doc, "personAvatar"), ANDROID, "importantForAccessibility"));
        assertEquals("no", attr(findById(doc, "personName"), ANDROID, "importantForAccessibility"));
        for (String id : new String[] {"personPrimaryAction", "personSecondaryAction"}) {
            Element button = findById(doc, id);
            assertEquals("com.google.android.material.button.MaterialButton", button.getTagName());
            assertEquals("@dimen/min_touch_target", attr(button, ANDROID, "minHeight"));
        }
        String xml = readRes("layout/item_person.xml").toLowerCase(java.util.Locale.ROOT);
        assertFalse(xml.contains("phone"));
        assertFalse(xml.contains("email"));
        assertFalse(xml.contains("presence"));
    }

    @Test
    public void contactsAndActivityExposeThePeopleDestination() throws Exception {
        Document contacts = parse("layout/fragment_contacts.xml");
        Element entry = findById(contacts, "friendsEntry");
        assertEquals("com.nexachat.core.ui.components.SettingsRowView", entry.getTagName());
        assertEquals("@drawable/bg_grouped_list_band", attr(entry, ANDROID, "background"));
        assertEquals("true", attr(entry, ANDROID, "clipToOutline"));

        Document activity = parse("layout/fragment_activity.xml");
        Element cta = findById(activity, "activityFindFriends");
        assertEquals("com.google.android.material.button.MaterialButton", cta.getTagName());
        assertEquals("@string/people_find_friends", attr(cta, ANDROID, "text"));
        assertEquals("@dimen/min_touch_target", attr(cta, ANDROID, "minHeight"));

        Document nav = parse("navigation/nav_main.xml");
        Element destination = findById(nav, "peopleFragment");
        assertEquals("com.nexachat.feature.people.ui.PeopleFragment", attr(destination, ANDROID, "name"));
        assertEquals("@string/people_title", attr(destination, ANDROID, "label"));

        String contactsSource = read("java/com/nexachat/feature/contacts/ui/ContactsFragment.java");
        assertTrue(contactsSource.contains("R.id.peopleFragment"));
        assertTrue(contactsSource.contains("R.string.people_entry_title"));
        String activitySource = read("java/com/nexachat/feature/activity/ui/ActivityFragment.java");
        assertTrue(activitySource.contains("R.id.peopleFragment"));
    }

    @Test
    public void peopleRefreshesAfterFriendRequestFromProfileSheet() throws Exception {
        String sheet = read("java/com/nexachat/feature/feed/ui/AuthorProfileSheetFragment.java");
        assertTrue(sheet.contains("RESULT_FRIEND_REQUESTED"));
        assertTrue(sheet.contains("setFragmentResult(\n                                RESULT_FRIEND_REQUESTED"));
        assertTrue(sheet.contains("Friendship.OUTGOING_PENDING"));
        String fragment = read("java/com/nexachat/feature/people/ui/PeopleFragment.java");
        assertTrue(fragment.contains("getChildFragmentManager().setFragmentResultListener("));
        assertTrue(fragment.contains("AuthorProfileSheetFragment.RESULT_FRIEND_REQUESTED"));
        assertTrue(fragment.contains("viewModel.refresh()"));
    }

    @Test
    public void peopleScreenKeepsLayeringAndSessionBoundaries() throws Exception {
        String fragment = read("java/com/nexachat/feature/people/ui/PeopleFragment.java");
        assertFalse(fragment.contains("@Inject"));
        assertFalse(fragment.contains("core.network.dto"));
        assertFalse(fragment.contains("FriendsRepository friendsRepository"));
        assertTrue(fragment.contains("AuthorProfileSheetFragment.newInstance"));
        assertTrue(fragment.contains("SafeNavigation.navigateIfAt"));
        assertTrue(fragment.contains("A11yContainerRules.suppressFocusTarget"));

        String viewModel = read("java/com/nexachat/feature/people/viewmodel/PeopleViewModel.java");
        assertFalse(viewModel.contains("core.network.dto"));
        assertTrue(viewModel.contains("people_done_request"));
        assertTrue(viewModel.contains("LoadFailure.STALE"));

        String repository = read("java/com/nexachat/feature/people/repository/FriendsRepository.java");
        assertTrue(repository.contains("SessionBoundRequest"));
        assertTrue(repository.contains("operations.track"));
        assertTrue(repository.contains("isSessionCurrent"));
        assertTrue(read("java/com/nexachat/feature/people/api/FriendsApi.java").contains("@Tag"));

        String adapter = read("java/com/nexachat/feature/people/adapter/PeopleAdapter.java");
        assertTrue(adapter.contains("people_view_profile"));
        assertTrue(adapter.contains("people_action_for"));
        assertTrue(adapter.contains("setOnlineStatus(null)"));
    }

    @Test
    public void contactDetailOffersFriendRequestAndScrollsAboveIme() throws Exception {
        String binder = read("java/com/nexachat/feature/contacts/ui/ContactDetailBinder.java");
        assertTrue(binder.contains("R.string.people_action_request"));
        assertTrue(binder.contains("viewModel.requestSelectedFriend()"));
        assertTrue(binder.contains("FormDialogs.resizeAboveIme(dialog)"));
        assertTrue(binder.contains("FormDialogs.fitScrollableContent(dialog, scroll)"));
        assertTrue(binder.contains("FormDialogs.dialogContext(fragment.requireContext())"));
        String viewModel = read("java/com/nexachat/feature/contacts/viewmodel/ContactsViewModel.java");
        assertTrue(viewModel.contains("requestSelectedFriend()"));
        assertTrue(viewModel.contains("FriendsRepository.Action.REQUEST"));
    }

    @Test
    public void peoplePolishKeepsFiltersVisibleAndCompletesActionsAndContext() throws Exception {
        Document portrait = parse("layout/fragment_people.xml");
        Element portraitFilters = findById(portrait, "peopleFilterScroll");
        assertEquals("LinearLayout", portraitFilters.getTagName());
        Element portraitChips = findById(portrait, "peopleFilterChips");
        assertEquals("false", attr(portraitChips, APP, "singleLine"));
        assertEquals("match_parent", attr(portraitChips, ANDROID, "layout_width"));

        Document landscape = parse("layout-land/fragment_people.xml");
        Element landscapeFilters = findById(landscape, "peopleFilterScroll");
        assertEquals("LinearLayout", landscapeFilters.getTagName());
        Element rail = findById(landscape, "peopleFilterRail");
        assertEquals("HorizontalScrollView", rail.getTagName());
        Element landscapeChips = findById(landscape, "peopleFilterChips");
        assertEquals("true", attr(landscapeChips, APP, "singleLine"));
        assertEquals("wrap_content", attr(landscapeChips, ANDROID, "layout_width"));

        String peopleLayout = readRes("values/people_layout.xml");
        assertTrue(peopleLayout.contains("Widget.NexaChat.Chip.PeopleFilter"));
        assertTrue(peopleLayout.contains("checkedIconVisible\">false"));

        Document person = parse("layout/item_person.xml");
        assertEquals("FrameLayout", findById(person, "personAvatarFrame").getTagName());
        assertEquals("ImageView", findById(person, "personBadge").getTagName());
        assertEquals("TextView", findById(person, "personTag").getTagName());
        assertEquals("gone", attr(findById(person, "personTag"), ANDROID, "visibility"));
        assertEquals("2", attr(findById(person, "personPrimaryAction"), ANDROID, "layout_weight"));
        assertEquals("1", attr(findById(person, "personSecondaryAction"), ANDROID, "layout_weight"));
        assertEquals("@dimen/space_sm", attr(findById(person, "personPrimaryAction"), ANDROID, "paddingHorizontal"));
        assertEquals("@dimen/space_sm", attr(findById(person, "personSecondaryAction"), ANDROID, "paddingHorizontal"));

        Document menu = parse("menu/menu_people.xml");
        findById(menu, "action_people_info");
        findById(menu, "action_people_qr");

        String fragment = read("java/com/nexachat/feature/people/ui/PeopleFragment.java");
        for (String required : new String[] {
                "inflateMenu(R.menu.menu_people)", "showInfoDialog()", "openQrScanner()",
                "QrFriendSheetFragment.newInstance(null, null, true)",
                "scrollSelectedFilterIntoView(selected)", "peopleFilterRail",
                "people_empty_suggestions_hint", "people_refresh", "state.getHighlightedUserId()"}) {
            assertTrue("Missing " + required, fragment.contains(required));
        }
        String adapter = read("java/com/nexachat/feature/people/adapter/PeopleAdapter.java");
        for (String required : new String[] {
                "people_view_profile_status", "people_status_new", "people_status_suggestions",
                "ic_person_add", "ic_check_circle", "highlightedUserId", "setActionWeights"}) {
            assertTrue("Missing " + required, adapter.contains(required));
        }

        String english = readRes("values/strings.xml");
        String vietnamese = readRes("values-vi/strings.xml");
        for (String key : new String[] {
                "people_info_title", "people_view_profile_status", "people_status_suggestions",
                "people_status_incoming", "people_status_outgoing", "people_status_friends",
                "people_status_new", "people_empty_suggestions_hint", "people_empty_incoming_hint",
                "people_empty_outgoing_hint", "people_empty_friends_hint", "people_see_incoming",
                "people_see_friends", "people_refresh"}) {
            assertTrue("Missing EN " + key, english.contains("name=\"" + key + "\""));
            assertTrue("Missing VI " + key, vietnamese.contains("name=\"" + key + "\""));
        }
    }

    private static Document parse(String relative) throws Exception {
        File file = new File("src/main/res/" + relative);
        assertTrue("missing " + file, file.isFile());
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    private static Element findById(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (id.equals(attr(element, ANDROID, "id"))) {
                return element;
            }
            if (("@" + "+id/" + id).equals(attr(element, ANDROID, "id"))) {
                return element;
            }
        }
        assertNotNull("Missing id " + id, null);
        return null;
    }

    private static String attr(Element element, String namespace, String name) {
        return element.getAttributeNS(namespace, name);
    }

    private static String attr(Element element, String name) {
        return element.getAttribute(name);
    }

    private static String read(String relative) throws Exception {
        Path[] candidates = new Path[] {
                Path.of("src/main", relative),
                Path.of("app/src/main", relative),
                Path.of("android/app/src/main", relative)
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing source " + relative);
    }

    private static String readRes(String relative) throws Exception {
        Path[] candidates = new Path[] {
                Path.of("src/main/res", relative),
                Path.of("app/src/main/res", relative),
                Path.of("android/app/src/main/res", relative)
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing resource " + relative);
    }
}
