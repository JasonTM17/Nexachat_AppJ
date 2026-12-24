package com.nexachat.user;

import org.junit.jupiter.api.Test;
import org.mockito.invocation.Invocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import com.nexachat.user.repository.AccountDeletionJdbcSupport;
/** Regressions for canonical lock order and revision bumps during account deletion (R-5). */
public class AccountDeletionLockOrderTest {

    @Test
    public void deleteRemainingUserRecordsLocksReportsAndMessageAlertsDeterministically() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JdbcTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(jdbc);

        AccountDeletionJdbcSupport support = new AccountDeletionJdbcSupport(provider);
        UUID userId = UUID.randomUUID();
        when(jdbc.queryForList(
                org.mockito.ArgumentMatchers.contains("FROM account_notes"),
                org.mockito.ArgumentMatchers.eq(String.class),
                org.mockito.ArgumentMatchers.eq(userId)))
                .thenReturn(List.of("notes/key.jpg"));
        when(jdbc.queryForList(
                org.mockito.ArgumentMatchers.contains("FROM pending_presigned_uploads"),
                org.mockito.ArgumentMatchers.eq(String.class),
                org.mockito.ArgumentMatchers.eq(userId)))
                .thenReturn(List.of("attachments/pending.png"));
        List<String> noteKeys = support.deleteRemainingUserRecords(userId);
        assertThat(noteKeys).containsExactly("notes/key.jpg", "attachments/pending.png");

        List<String> updateSqls = mockingDetails(jdbc).getInvocations().stream()
                .filter(inv -> "update".equals(inv.getMethod().getName()))
                .map(Invocation::getArguments)
                .filter(args -> args.length > 0 && args[0] instanceof String)
                .map(args -> (String) args[0])
                .toList();

        assertThat(updateSqls)
                .anySatisfy(sql -> assertThat(sql)
                        .contains("FROM reports")
                        .contains("ORDER BY id FOR UPDATE")
                        .contains("assignee_id = NULL")
                        .contains("assignment_revision = r.assignment_revision + 1"))
                .anySatisfy(sql -> assertThat(sql)
                        .contains("FROM message_alerts")
                        .contains("ORDER BY id FOR UPDATE")
                        .contains("assignee_id = NULL")
                        .contains("assigned_at = NULL")
                        .contains("updated_at = now()"));

        assertThat(updateSqls).contains("DELETE FROM personal_wallpapers WHERE user_id = ?");
        int reportsIdx = indexMatching(updateSqls, "FROM reports");
        int alertsIdx = indexMatching(updateSqls, "FROM message_alerts");
        int notesIdx = indexMatching(updateSqls, "DELETE FROM account_notes");
        assertThat(reportsIdx).isGreaterThanOrEqualTo(0);
        assertThat(alertsIdx).isGreaterThan(reportsIdx);
        assertThat(notesIdx).isGreaterThan(alertsIdx);

        List<String> querySqls = mockingDetails(jdbc).getInvocations().stream()
                .filter(inv -> "queryForList".equals(inv.getMethod().getName()))
                .map(Invocation::getArguments)
                .filter(args -> args.length > 0 && args[0] instanceof String)
                .map(args -> (String) args[0])
                .toList();
        assertThat(querySqls).anySatisfy(sql -> assertThat(sql)
                .contains("FROM pending_presigned_uploads")
                .contains("FOR UPDATE SKIP LOCKED")
                .contains("DELETE FROM pending_presigned_uploads")
                .contains("RETURNING"));
    }

    @Test
    public void softDeleteFeedContentUpdatesPublicCommentsBeforePublicPostsAtomically() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JdbcTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(jdbc);

        AccountDeletionJdbcSupport support = new AccountDeletionJdbcSupport(provider);
        support.softDeleteFeedContent(UUID.randomUUID());

        List<String> updateSqls = mockingDetails(jdbc).getInvocations().stream()
                .filter(inv -> "update".equals(inv.getMethod().getName()))
                .map(Invocation::getArguments)
                .filter(args -> args.length > 0 && args[0] instanceof String)
                .map(args -> (String) args[0])
                .toList();

        assertThat(updateSqls).hasSize(3);
        String firstSql = updateSqls.getFirst();
        assertThat(firstSql)
                .contains("UPDATE public_comments")
                .contains("RETURNING c.post_id, c.hidden_at")
                .contains("FROM public_posts")
                .contains("ORDER BY id")
                .contains("FOR UPDATE")
                .contains("UPDATE public_posts p")
                .contains("SET comment_count")
                .contains("deleted_at = CASE");
        assertThat(firstSql.indexOf("UPDATE public_comments"))
                .isLessThan(firstSql.indexOf("UPDATE public_posts p"));
        assertThat(updateSqls.get(1)).isEqualTo("DELETE FROM public_comment_reactions WHERE user_id = ?");
        assertThat(updateSqls.get(2)).isEqualTo("DELETE FROM public_post_reactions WHERE user_id = ?");
    }

    @Test
    public void optOutLocksUserRowBeforeModifyingConversationAiOptOuts() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JdbcTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(jdbc);
        var repo = new com.nexachat.summary.repository.JdbcConversationAiOptOutRepository(provider);
        UUID conversationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        repo.optOut(conversationId, userId);
        repo.clearOptOut(conversationId, userId);

        List<String> sqls = mockingDetails(jdbc).getInvocations().stream()
                .map(inv -> inv.getMethod().getName() + ":" + (inv.getArguments().length > 0 ? inv.getArguments()[0] : ""))
                .toList();
        int firstLock = -1;
        int firstOptOutInsert = -1;
        for (int i = 0; i < sqls.size(); i++) {
            String s = sqls.get(i);
            if (firstLock < 0 && s.contains("SELECT id FROM users WHERE id = ? FOR KEY SHARE")) {
                firstLock = i;
            }
            if (firstOptOutInsert < 0 && s.contains("INSERT INTO conversation_ai_opt_outs")) {
                firstOptOutInsert = i;
            }
        }
        assertThat(firstLock).isGreaterThanOrEqualTo(0);
        assertThat(firstOptOutInsert).isGreaterThan(firstLock);
    }

    private static int indexMatching(List<String> sqls, String fragment) {
        for (int i = 0; i < sqls.size(); i++) {
            if (sqls.get(i).contains(fragment)) {
                return i;
            }
        }
        return -1;
    }
}
