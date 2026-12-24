package com.nexachat.archive;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.archive.repository.ArchiveRepository;
public class ArchiveLinkQueryIndexTest {

    @Test
    public void findLinkMessagePageAppliesTrigramHttpPrefilterBeforeRegex() throws Exception {
        Method method = ArchiveRepository.class.getMethod(
                "findLinkMessagePage",
                UUID.class, UUID.class, UUID.class, Instant.class, Instant.class, Long.class, Pageable.class);
        Query query = method.getAnnotation(Query.class);
        assertThat(query).isNotNull();
        String sql = query.value();
        int ilikeIdx = sql.indexOf("public.f_unaccent(m.content) ILIKE '%http%'");
        int regexIdx = sql.indexOf("m.content ~* 'https{0,1}://'");
        assertThat(ilikeIdx).isPositive();
        assertThat(regexIdx).isGreaterThan(ilikeIdx);
    }
}
