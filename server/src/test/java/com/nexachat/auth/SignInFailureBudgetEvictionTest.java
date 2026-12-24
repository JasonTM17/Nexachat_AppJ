package com.nexachat.auth;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.MutableTimeMeter;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.auth.config.SignInBudgetProperties;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.SignInFailureBudget;
import com.nexachat.auth.support.LockoutStore;
/**
 * B2-T3: Flooding RateLimitService with 10,001 unrelated keys cannot evict SignInFailureBudget lockouts.
 */
public class SignInFailureBudgetEvictionTest {

    @Test
    public void sprayOfTenThousandOneUnrelatedKeysCannotEvictAccountLockout() {
        MutableTimeMeter meter = new MutableTimeMeter();
        RateLimitService generalBuckets = new RateLimitService(10_000, Duration.ofMinutes(15), meter);
        LockoutStore lockoutStore = new LockoutStore(meter);
        SignInBudgetProperties properties = new SignInBudgetProperties();
        properties.setMaxFailures(3);
        properties.setWindowSeconds(900);

        SignInFailureBudget budget = new SignInFailureBudget(lockoutStore, generalBuckets, properties);
        String victimAccount = "phone|+84901234567";

        budget.chargeAttempt(victimAccount);
        budget.chargeAttempt(victimAccount);
        budget.chargeAttempt(victimAccount);
        assertThatThrownBy(() -> budget.chargeAttempt(victimAccount))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.SIGN_IN_LOCKED);

        // Spray 10,001 distinct IP keys through RateLimitService to evict its full LRU.
        for (int i = 0; i < 10_001; i++) {
            generalBuckets.tryConsume("auth:ip:10.0." + (i / 256) + "." + (i % 256), 5, Duration.ofMinutes(1));
        }

        assertThat(generalBuckets.bucketCount()).isLessThanOrEqualTo(10_000);
        assertThatThrownBy(() -> budget.chargeAttempt(victimAccount))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.SIGN_IN_LOCKED);

        // Resetting RateLimitService (used across IT cases) clears LockoutStore cleanly too.
        generalBuckets.reset();
        budget.chargeAttempt(victimAccount);
    }
}
