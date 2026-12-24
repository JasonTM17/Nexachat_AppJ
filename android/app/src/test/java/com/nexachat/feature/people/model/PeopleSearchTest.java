package com.nexachat.feature.people.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class PeopleSearchTest {

    @Test
    public void foldMatchesWebDiacriticCaseAndDWeights() {
        assertEquals("dang van a", PeopleSearch.fold("  Đặng Văn A  "));
        assertEquals("nguyen thi binh", PeopleSearch.fold("Nguyễn Thị Bình"));
        assertEquals("", PeopleSearch.fold(null));
    }

    @Test
    public void matchesIsFoldedSubstringOverDisplayName() {
        assertTrue(PeopleSearch.matches("Đặng Văn A", "dang"));
        assertTrue(PeopleSearch.matches("Người 17", "NGUOI 17"));
        assertTrue(PeopleSearch.matches("Lan", "   "));
        assertFalse(PeopleSearch.matches("Lan", "minh"));
    }
}
