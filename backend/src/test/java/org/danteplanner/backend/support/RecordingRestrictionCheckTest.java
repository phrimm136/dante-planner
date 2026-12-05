package org.danteplanner.backend.support;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.restriction.PrivateWrite;
import org.danteplanner.backend.support.RecordingRestrictionCheck.Decision;
import org.danteplanner.backend.user.entity.User;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;

class RecordingRestrictionCheckTest {

    private final FakeUsers users = new FakeUsers();
    private final RecordingRestrictionCheck check = new RecordingRestrictionCheck();

    @Test
    void clear_WhenTheUserIsBanned_RecordsTheCheckAndRefusesAsTheRealCheckDoes() {
        User banned = users.add(TestDataFactory.unsavedUser(1L));
        TestDataFactory.ban(banned, Instant.now(), null);

        assertRejected(() -> ProofScope.around(() -> check.clear(Proofs.heldAccount(users.findById(banned.getId())))))
                .withCode("USER_BANNED");

        assertThat(check.decisions()).containsExactly(Decision.CHECKED);
        assertThat(check.clearances()).isEmpty();
    }

    @Test
    void record_WhenGivenAPrivateWrite_RecordsThePrivateDecision() {
        check.record(new PrivateWrite());

        assertThat(check.decisions()).containsExactly(Decision.PRIVATE);
        assertThat(check.clearances()).containsExactly(new PrivateWrite());
    }
}
