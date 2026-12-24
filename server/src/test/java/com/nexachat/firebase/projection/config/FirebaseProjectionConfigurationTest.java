package com.nexachat.firebase.projection.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.firebase.projection.scheduler.FirebaseAuthorizationBackfillJob;
import com.nexachat.firebase.projection.scheduler.FirebaseAuthorizationLeaseSweepJob;
import com.nexachat.firebase.projection.service.FirebaseAuthorizationProjectionService;
public class FirebaseProjectionConfigurationTest {

    @Test
    public void projectionBeansAreAbsentWhenRealtimeFlagsUseTheirDefaults() {
        new ApplicationContextRunner()
                .withUserConfiguration(FirebaseProjectionConfiguration.class)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(FirebaseAuthorizationProjectionService.class);
                    assertThat(context).doesNotHaveBean(FirebaseAuthorizationBackfillJob.class);
                    assertThat(context).doesNotHaveBean(FirebaseAuthorizationLeaseSweepJob.class);
                });
    }
}
