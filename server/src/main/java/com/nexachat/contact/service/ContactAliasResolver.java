package com.nexachat.contact.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Resolves the caller's private contact aliases for a batch of user ids.
 *
 * <p>Aliases belong to one owner's address book, so they must only be applied
 * to read models built for that owner (inbox rows, direct conversation
 * members, friend lists). A blank or whitespace-only alias is treated as
 * unset and falls back to the user's own display name.
 */
@Component
public class ContactAliasResolver {

    private final JdbcTemplate jdbc;

    public ContactAliasResolver(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns non-blank aliases keyed by contact user id for {@code viewerId}. */
    public Map<UUID, String> resolveAll(UUID viewerId, Collection<UUID> userIds) {
        if (viewerId == null || userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        UUID[] ids = userIds.stream().filter(Objects::nonNull).distinct().toArray(UUID[]::new);
        if (ids.length == 0) {
            return Map.of();
        }
        Map<UUID, String> aliases = new HashMap<>();
        jdbc.query(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    SELECT contact_user_id, btrim(alias_name) AS alias_name
                    FROM contacts
                    WHERE owner_id = ?
                      AND contact_user_id = ANY(?)
                      AND alias_name IS NOT NULL
                      AND btrim(alias_name) <> ''
                    """);
            ps.setObject(1, viewerId);
            Array idArray = connection.createArrayOf("uuid", ids);
            ps.setArray(2, idArray);
            return ps;
        }, rs -> {
            aliases.put(rs.getObject(1, UUID.class), rs.getString(2));
        });
        return aliases;
    }

    /** Applies the alias override to a display name, or keeps the fallback. */
    public static String label(Map<UUID, String> aliases, UUID userId, String displayName) {
        String alias = aliases.get(userId);
        return alias != null && !alias.isBlank() ? alias : displayName;
    }
}
