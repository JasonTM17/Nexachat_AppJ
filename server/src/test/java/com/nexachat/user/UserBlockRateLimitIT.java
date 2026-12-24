package com.nexachat.user;

import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * Regression coverage for B2 bug 3: {@code POST/DELETE /api/v1/users/{id}/block}
 * share a per-user 60/min bucket, and a rejected request is stopped before
 * {@link UserBlockService} so it cannot write a block edge.
 */
public class UserBlockRateLimitIT extends FeatureItSupport {

    @Test
    public void burstOverSixtyBlockMutationsIsLimitedWithoutChangingState() throws Exception {
        Actor blocker = newUser("Blocker");
        Actor target = newUser("Target");
        String path = "/api/v1/users/" + target.id() + "/block";

        // 30 block + 30 unblock mutations exhaust the 60/min bucket. Each
        // completes as 204; the last one (DELETE) leaves no block edge.
        for (int i = 0; i < 60; i++) {
            if (i % 2 == 0) {
                postAs(blocker, path, null).andExpect(status().isNoContent());
            } else {
                deleteAs(blocker, path).andExpect(status().isNoContent());
            }
        }
        assertThat(countRows("SELECT count(*) FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?",
                blocker.id(), target.id())).isZero();

        // The 61st mutation is rejected before the service runs: no row appears.
        postAs(blocker, path, null)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").isNumber());
        assertThat(countRows("SELECT count(*) FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?",
                blocker.id(), target.id())).isZero();

        // A DELETE from the same exhausted bucket is limited too.
        deleteAs(blocker, path)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));

        // The GET probe stays unthrottled for the exhausted user, and another
        // user keeps an independent bucket.
        for (int i = 0; i < 65; i++) {
            getAs(blocker, path).andExpect(status().isOk())
                    .andExpect(jsonPath("$.blocked").value(false));
        }
        Actor other = newUser("OtherBlocker");
        postAs(other, path, null).andExpect(status().isNoContent());
        assertThat(countRows("SELECT count(*) FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?",
                other.id(), target.id())).isOne();
    }

    @Test
    public void normalBlockUnblockFlowStaysIdempotentUnderTheLimit() throws Exception {
        Actor blocker = newUser("NormalBlocker");
        Actor target = newUser("NormalTarget");
        String path = "/api/v1/users/" + target.id() + "/block";

        postAs(blocker, path, null).andExpect(status().isNoContent());
        postAs(blocker, path, null).andExpect(status().isNoContent());
        getAs(blocker, path).andExpect(status().isOk()).andExpect(jsonPath("$.blocked").value(true));

        deleteAs(blocker, path).andExpect(status().isNoContent());
        deleteAs(blocker, path).andExpect(status().isNoContent());
        getAs(blocker, path).andExpect(status().isOk()).andExpect(jsonPath("$.blocked").value(false));
    }
}
