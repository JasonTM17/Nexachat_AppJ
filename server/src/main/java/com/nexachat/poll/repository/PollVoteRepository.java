package com.nexachat.poll.repository;

import com.nexachat.poll.dto.PollVoteRow;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import com.nexachat.poll.entity.PollVote;
import com.nexachat.poll.entity.PollVoteId;
/**
 * Vote writes are deliberately statement-based: {@code delete + insert} runs
 * under the poll row lock, and {@code ON CONFLICT DO NOTHING} makes the
 * composite key the final guard if a concurrent writer ever slips past it.
 */
public interface PollVoteRepository extends JpaRepository<PollVote, PollVoteId> {

    // Public polls still need one row per vote for their voter lists. Anonymous
    // polls need only per-option counts, own selection, and a distinct-voter
    // total (the grouping-set row with a null optionId). A single statement
    // keeps all results on the same snapshot, including mixed pages.
    @Query(value = """
            SELECT v.poll_id AS "pollId", v.option_id AS "optionId",
                   v.user_id AS "userId", CAST(1 AS bigint) AS "voteCount",
                   (v.user_id = :viewerId) AS "viewerSelected"
            FROM poll_votes v
            JOIN polls p ON p.id = v.poll_id
            WHERE v.poll_id IN (:pollIds) AND NOT p.anonymous
            UNION ALL
            SELECT v.poll_id, v.option_id, CAST(NULL AS uuid),
                   CASE WHEN GROUPING(v.option_id) = 1 THEN COUNT(DISTINCT v.user_id)
                        ELSE COUNT(*) END,
                   BOOL_OR(v.user_id = :viewerId)
            FROM poll_votes v
            JOIN polls p ON p.id = v.poll_id
            WHERE v.poll_id IN (:pollIds) AND p.anonymous
            GROUP BY GROUPING SETS ((v.poll_id, v.option_id), (v.poll_id))
            """, nativeQuery = true)
    List<PollVoteRow> findResultRowsByPollIds(@Param("pollIds") Collection<UUID> pollIds,
                                             @Param("viewerId") UUID viewerId);

    @Query("""
            SELECT v.option.id FROM PollVote v
            WHERE v.poll.id = :pollId AND v.user.id = :userId
            ORDER BY v.option.position
            """)
    List<UUID> findOptionIdsByPollAndUser(@Param("pollId") UUID pollId,
                                          @Param("userId") UUID userId);

    @Modifying
    @Query("DELETE FROM PollVote v WHERE v.poll.id = :pollId AND v.user.id = :userId")
    int deleteByPollAndUser(@Param("pollId") UUID pollId, @Param("userId") UUID userId);

    @Modifying
    @Query(value = """
            INSERT INTO poll_votes (poll_id, option_id, user_id)
            VALUES (:pollId, :optionId, :userId)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertVote(@Param("pollId") UUID pollId,
                   @Param("optionId") UUID optionId,
                   @Param("userId") UUID userId);
}
