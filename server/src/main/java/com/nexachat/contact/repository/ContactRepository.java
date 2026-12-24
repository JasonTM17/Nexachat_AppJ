package com.nexachat.contact.repository;

import com.nexachat.contact.dto.ContactResponse;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import com.nexachat.contact.entity.Contact;
import com.nexachat.contact.entity.ContactId;
public interface ContactRepository extends JpaRepository<Contact, ContactId> {

    /** Only reciprocal address-book entries qualify for phone disclosure. */
    @Query("""
            SELECT c.contactUser.id FROM Contact c
            JOIN Contact peer ON peer.owner.id = c.contactUser.id AND peer.contactUser.id = c.owner.id
            WHERE c.owner.id = :ownerId AND c.contactUser.id IN :contactUserIds
            """)
    List<UUID> findMutualContactUserIdsAmong(@Param("ownerId") UUID ownerId,
                                             @Param("contactUserIds") Collection<UUID> contactUserIds);

    /**
     * Keep unilateral contacts and aliases in the list without projecting a phone.
     * The reverse edge is unique by the contacts primary key, so neither the
     * paging limit nor the number of queries depends on reciprocity.
     */
    @Query("""
            SELECT new com.nexachat.contact.dto.ContactResponse(
                       u.id, CASE WHEN peer.owner.id IS NOT NULL THEN u.phone ELSE NULL END,
                       u.displayName, c.aliasName, u.avatarUrl, c.createdAt)
            FROM Contact c JOIN c.contactUser u
            LEFT JOIN Contact peer ON peer.owner.id = u.id AND peer.contactUser.id = c.owner.id
            WHERE c.owner.id = :ownerId
            ORDER BY u.displayName
            """)
    List<ContactResponse> findAllByOwnerId(@Param("ownerId") UUID ownerId, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM Contact c WHERE c.owner.id = :userId OR c.contactUser.id = :userId")
    void deleteAllInvolvingUser(@Param("userId") UUID userId);
}
