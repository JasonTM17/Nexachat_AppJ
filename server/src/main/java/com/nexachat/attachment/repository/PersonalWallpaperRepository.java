package com.nexachat.attachment.repository;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.repository.UserRepository;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import com.nexachat.attachment.model.PersonalWallpaper;
@Repository
public class PersonalWallpaperRepository {
    private final JdbcTemplate jdbc;
    private final UserRepository users;

    public PersonalWallpaperRepository(JdbcTemplate jdbc, UserRepository users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public PersonalWallpaper get(UUID owner) {
        return jdbc.query("""
                SELECT w.revision, w.preset, w.photo
                FROM personal_wallpapers w JOIN users u ON w.user_id = u.id
                WHERE u.id = ? AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                """, (rs, i) -> new PersonalWallpaper(rs.getObject(1, UUID.class),
                rs.getString(2), rs.getBytes(3)), owner).stream().findFirst().orElse(PersonalWallpaper.EMPTY);
    }

    @Transactional
    public PersonalWallpaper replace(UUID owner, UUID expected, PersonalWallpaper value) {
        var writer = users.findByIdForUpdate(owner).filter(user -> user.getDeletedAt() == null)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.UNAUTHORIZED));
        if (writer.isSuspended()) throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED);
        if (!Objects.equals(expected, get(owner).revision())) {
            throw ApiException.of(ApiErrorCode.SOCIAL_SETTINGS_CONFLICT);
        }
        // Purge both content columns on reset but never reuse the initial null revision.
        jdbc.update("""
                    INSERT INTO personal_wallpapers(user_id, revision, preset, photo) VALUES (?, ?, ?, ?)
                    ON CONFLICT (user_id) DO UPDATE SET revision = EXCLUDED.revision,
                        preset = EXCLUDED.preset, photo = EXCLUDED.photo
                """, owner, value.revision(), value.preset(), value.photo());
        return value;
    }
}
