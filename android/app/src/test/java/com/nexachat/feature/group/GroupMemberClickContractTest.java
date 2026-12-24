package com.nexachat.feature.group;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
/** Group info member rows open the shared profile sheet instead of a dead ripple. */
public final class GroupMemberClickContractTest {

    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    @Test
    public void adapterBindsRowClicksToMemberProfile() throws Exception {
        String adapter = read("src/main/java/com/nexachat/feature/group/adapter/GroupMemberAdapter.java");
        assertTrue("row click must call the member-click listener",
                adapter.contains("itemView.setOnClickListener(v -> listener.onMemberClick(member.getUserId()))"));
        assertTrue("row becomes clickable/focusable so the ripple is a real action",
                adapter.contains("itemView.setClickable(true)") && adapter.contains("itemView.setFocusable(true)"));
        assertTrue("remove button keeps its own click target",
                adapter.contains("removeMember.setOnClickListener(v -> listener.onRemoveMember(member.getUserId()))"));

        Document row = parse("src/main/res/layout/item_group_member.xml");
        Element root = row.getDocumentElement();
        assertTrue("the ripple foreground now backs the row click",
                root.getAttributeNS(ANDROID, "foreground").contains("selectableItemBackground"));
    }

    @Test
    public void groupInfoOpensAuthorProfileSheetForTappedMember() throws Exception {
        String fragment = read("src/main/java/com/nexachat/feature/group/ui/GroupDetailFragment.java");
        assertTrue("member click is no longer an empty stub",
                fragment.contains("openMemberProfile(id);"));
        assertTrue(fragment.contains("void openMemberProfile(@NonNull String userId)"));
        assertTrue("member profile uses the existing author-profile sheet with the feed filter hidden",
                fragment.contains("AuthorProfileSheetFragment.newInstance(")
                        && fragment.contains("isMine,")
                        && fragment.contains("false)"));
        assertTrue("self detection comes from the loaded group state",
                fragment.contains("state.getMyUserId().equals(selected.getUserId())"));
        assertTrue("sheet is hosted on the fragment child manager with duplicate protection",
                fragment.contains("FragmentManager fm = getChildFragmentManager();")
                        && fragment.contains("fm.findFragmentByTag(AuthorProfileSheetFragment.TAG) != null"));
        assertFalse("unknown member ids must not open an empty sheet",
                fragment.contains("void openMemberProfile(@NonNull String userId) {}\n"));
    }

    private static Document parse(String relative) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(locate(relative).toFile());
    }

    private static String read(String relative) throws Exception {
        return new String(Files.readAllBytes(locate(relative)), StandardCharsets.UTF_8);
    }

    private static Path locate(String relative) {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
