package com.nexachat.feature.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.squareup.moshi.Moshi;
import org.junit.Test;
import com.nexachat.feature.group.dto.GroupInfoDto;
import com.nexachat.feature.group.model.GroupInfoCallStatus;
/** Null-safe parsing of the additive active-call fields and old-server fallbacks. */
public final class GroupCallStatusParsingTest {
    private final Moshi moshi = new Moshi.Builder().build();

    @Test
    public void activeCallDtoParsesServerShape() throws Exception {
        GroupCallActiveDto dto = moshi.adapter(GroupCallActiveDto.class)
                .fromJson("{\"active\":true,\"participants\":3,\"video\":true}");
        assertTrue(dto.isActive());
        assertTrue(dto.hasActiveFlag());
        assertEquals(3, dto.getParticipants());
        assertTrue(dto.isVideo());
        assertTrue(parse("{\"active\":false,\"participants\":0,\"video\":false}").hasActiveFlag());
    }

    @Test
    public void activeCallDtoMissingOrNullFieldsAreSafe() throws Exception {
        GroupCallActiveDto empty = moshi.adapter(GroupCallActiveDto.class).fromJson("{}");
        assertFalse(empty.isActive());
        assertFalse("missing active field is unusable, not a valid inactive answer",
                empty.hasActiveFlag());
        assertEquals(0, empty.getParticipants());
        assertFalse(empty.isVideo());

        GroupCallActiveDto nulls = moshi.adapter(GroupCallActiveDto.class)
                .fromJson("{\"active\":null,\"participants\":null,\"video\":null}");
        assertFalse(nulls.isActive());
        assertFalse(nulls.hasActiveFlag());
        assertEquals(0, nulls.getParticipants());
        assertFalse(nulls.isVideo());
    }

    @Test
    public void activeCallDtoRequiresActiveFlagAndPositiveCount() throws Exception {
        assertFalse(parse("{\"active\":true,\"participants\":0}").isActive());
        assertFalse(parse("{\"participants\":2}").isActive());
        assertFalse(parse("{\"active\":false,\"participants\":2}").isActive());
        GroupCallActiveDto negative = parse("{\"active\":true,\"participants\":-4}");
        assertFalse(negative.isActive());
        assertEquals(0, negative.getParticipants());
        assertFalse(parse("{\"active\":true,\"participants\":1,\"video\":false}").isVideo());
    }

    @Test
    public void groupInfoLegacyPayloadFallsBackToVoice() throws Exception {
        GroupInfoDto info = moshi.adapter(GroupInfoDto.class)
                .fromJson("{\"callParticipants\":2,\"mediaCount\":5}");
        assertTrue(info.isCallActive());
        assertEquals(2, info.activeCallParticipants());
        assertFalse(info.isCallVideo());
    }

    @Test
    public void groupInfoAdditiveFlagsAreParsedNullSafely() throws Exception {
        GroupInfoDto video = moshi.adapter(GroupInfoDto.class)
                .fromJson("{\"callParticipants\":2,\"callActive\":true,\"callVideo\":true}");
        assertTrue(video.isCallActive());
        assertTrue(video.isCallVideo());

        GroupInfoDto vetoed = moshi.adapter(GroupInfoDto.class)
                .fromJson("{\"callParticipants\":2,\"callActive\":false,\"callVideo\":true}");
        assertFalse(vetoed.isCallActive());
        assertFalse(GroupInfoCallStatus.resolve(null, vetoed).isActive());

        GroupInfoDto nulls = moshi.adapter(GroupInfoDto.class)
                .fromJson("{\"callParticipants\":1,\"callActive\":null,\"callVideo\":null}");
        assertTrue(nulls.isCallActive());
        assertFalse(nulls.isCallVideo());
    }

    @Test
    public void groupInfoCallStatusPrefersLiveStatusAndCarriesMediaType() {
        GroupCallActiveDto liveVideo = new GroupCallActiveDto(true, 2, true);
        GroupInfoDto legacyAudio = new GroupInfoDto();
        legacyAudio.callParticipants = 1;

        GroupInfoCallStatus fromLive = GroupInfoCallStatus.resolve(liveVideo, legacyAudio);
        assertTrue(fromLive.isActive());
        assertEquals(2, fromLive.participants());
        assertTrue(fromLive.isVideo());

        GroupInfoCallStatus fromLegacy = GroupInfoCallStatus.resolve(null, legacyAudio);
        assertTrue(fromLegacy.isActive());
        assertEquals(1, fromLegacy.participants());
        assertFalse(fromLegacy.isVideo());

        GroupInfoCallStatus skipped = GroupInfoCallStatus.resolve(
                GroupCallActiveDto.inactive(), legacyAudio);
        assertFalse(skipped.isActive());
        assertFalse(skipped.isVideo());
        assertEquals(0, GroupInfoCallStatus.resolve(null, null).participants());
        assertFalse(GroupInfoCallStatus.resolve(null, null).isActive());
    }

    private GroupCallActiveDto parse(String json) throws Exception {
        return moshi.adapter(GroupCallActiveDto.class).fromJson(json);
    }
}
