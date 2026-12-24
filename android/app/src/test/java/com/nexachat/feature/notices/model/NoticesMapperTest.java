package com.nexachat.feature.notices.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import com.nexachat.feature.notices.dto.NoticeDto;
import com.nexachat.feature.notices.repository.NoticesRepository;
public final class NoticesMapperTest {

    @Test
    public void mapKeepsServerOrderAndReadsUnreadState() {
        List<NoticesRepository.StaffNotice> mapped = NoticesMapper.map(List.of(
                new NoticeDto("n1", " warning ", " First body ", "a1",
                        "2026-12-18T10:00:00Z", null),
                new NoticeDto("n2", "WARNING", "Second body", null,
                        "2026-12-17T10:00:00Z", "2026-12-17T11:00:00Z")));

        assertEquals(2, mapped.size());
        NoticesRepository.StaffNotice first = mapped.get(0);
        assertEquals("n1", first.id());
        assertEquals("WARNING", first.kind());
        assertEquals("First body", first.body());
        assertEquals("a1", first.alertId());
        assertEquals("2026-12-18T10:00:00Z", first.createdAt());
        assertNull(first.readAt());
        assertTrue(first.unread());

        NoticesRepository.StaffNotice second = mapped.get(1);
        assertEquals("2026-12-17T11:00:00Z", second.readAt());
        assertFalse(second.unread());
    }

    @Test
    public void mapSkipsMalformedRowsAndDefaultsBlankFields() {
        List<NoticesRepository.StaffNotice> mapped = NoticesMapper.map(Arrays.asList(
                null,
                new NoticeDto("  ", "WARNING", "orphan", null, null, null),
                new NoticeDto("n1", null, null, " ", " ", " ")));

        assertEquals(1, mapped.size());
        NoticesRepository.StaffNotice row = mapped.get(0);
        assertEquals("n1", row.id());
        assertEquals("", row.kind());
        assertEquals("", row.body());
        assertNull(row.alertId());
        assertNull(row.createdAt());
        assertNull(row.readAt());
        assertTrue("blank readAt counts as unread", row.unread());
    }

    @Test
    public void mapHandlesNullAndEmptyLists() {
        assertTrue(NoticesMapper.map(null).isEmpty());
        assertTrue(NoticesMapper.map(List.of()).isEmpty());
    }

    @Test
    public void unreadCountCountsOnlyUnreadRows() {
        List<NoticesRepository.StaffNotice> notices = List.of(
                new NoticesRepository.StaffNotice("1", "WARNING", "a", null, null, null),
                new NoticesRepository.StaffNotice("2", "WARNING", "b", null, null, "2026-01-01T00:00:00Z"),
                new NoticesRepository.StaffNotice("3", "WARNING", "c", null, null, " "));
        assertEquals(2, NoticesMapper.unreadCount(notices));
        assertEquals(0, NoticesMapper.unreadCount(List.of()));
        assertEquals(0, NoticesMapper.unreadCount(null));
    }

    @Test
    public void withPendingReadMarksOnlyPendingUnreadRows() {
        List<NoticesRepository.StaffNotice> notices = List.of(
                new NoticesRepository.StaffNotice("1", "WARNING", "a", null, null, null),
                new NoticesRepository.StaffNotice("2", "WARNING", "b", null, null, null),
                new NoticesRepository.StaffNotice("3", "WARNING", "c", null, null, "2026-01-01T00:00:00Z"));
        List<NoticesRepository.StaffNotice> result = NoticesMapper.withPendingRead(
                notices, Set.of("1", "3"), "2026-12-18T12:00:00Z");

        assertFalse(result.get(0).unread());
        assertEquals("2026-12-18T12:00:00Z", result.get(0).readAt());
        assertTrue(result.get(1).unread());
        assertEquals("2026-01-01T00:00:00Z", result.get(2).readAt());
        assertEquals(notices, NoticesMapper.withPendingRead(notices, Set.of(), "ignored"));
    }

    @Test
    public void kindLabelsLocalizeWarningAndFallBackForUnknownKinds() {
        assertEquals(R.string.notices_kind_warning, NoticeText.kindLabelRes("WARNING"));
        assertEquals(R.string.notices_kind_warning, NoticeText.kindLabelRes("warning"));
        assertEquals(R.string.notices_kind_generic, NoticeText.kindLabelRes(null));
        assertEquals(R.string.notices_kind_generic, NoticeText.kindLabelRes("OTHER"));
    }
}
