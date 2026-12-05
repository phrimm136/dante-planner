package org.danteplanner.backend.moderation;

import java.time.Instant;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.shared.failure.Result;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DerivedProofTest {

    private static final long USER_ID = 5L;

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private static final String DEAD = "outside the transaction that took its lock";

    @Test
    void unrestrictedMember_WhenTheHeldAccountIsBanned_AnswersTheBan() {
        Instant bannedAt = NOW.minusSeconds(60);

        Result<UnrestrictedMember, Restriction.Imposed> parsed = ProofScope.around(
                () -> UnrestrictedMember.parse(held(UserRole.NORMAL, bannedAt, null), NOW));

        assertThat(parsed).isEqualTo(Result.err(new Restriction.Banned(bannedAt)));
    }

    @Test
    void unrestrictedMember_WhenTheHeldAccountIsTimedOut_AnswersTheTimeout() {
        Instant until = NOW.plusSeconds(60);

        Result<UnrestrictedMember, Restriction.Imposed> parsed = ProofScope.around(
                () -> UnrestrictedMember.parse(held(UserRole.NORMAL, null, until), NOW));

        assertThat(parsed).isEqualTo(Result.err(new Restriction.TimedOut(until)));
    }

    @Test
    void unrestrictedMember_WhenTheTimeoutHasRunOut_AnswersTheMember() {
        long userId = ProofScope.around(() -> switch (UnrestrictedMember.parse(
                held(UserRole.NORMAL, null, NOW.minusSeconds(1)), NOW)) {
            case Result.Ok<UnrestrictedMember, Restriction.Imposed>(UnrestrictedMember member) -> member.userId();
            case Result.Err<UnrestrictedMember, Restriction.Imposed> refused -> 0L;
        });

        assertThat(userId).isEqualTo(USER_ID);
    }

    @Test
    void staffMember_WhenTheRoleReachesTheMinimum_AnswersTheStaffMember() {
        Object answer = ProofScope.around(() -> switch (StaffMember.parse(held(UserRole.MODERATOR, null, null),
                UserRole.MODERATOR, NOW)) {
            case Result.Ok<StaffMember, StaffMember.Refusal>(StaffMember staff) -> staff.role();
            case Result.Err<StaffMember, StaffMember.Refusal> refused -> refused;
        });

        assertThat(answer).isEqualTo(UserRole.MODERATOR);
    }

    @Test
    void staffMember_WhenTheRoleIsBelowTheMinimum_AnswersTheRefusal() {
        Result<StaffMember, StaffMember.Refusal> parsed = ProofScope.around(
                () -> StaffMember.parse(held(UserRole.MODERATOR, null, null), UserRole.ADMIN, NOW));

        assertThat(parsed).isEqualTo(Result.err(new StaffMember.RankBelow(UserRole.MODERATOR, UserRole.ADMIN)));
    }

    @Test
    void staffMember_WhenTheHeldAccountIsBanned_AnswersTheBanBeforeTheRank() {
        Instant bannedAt = NOW.minusSeconds(60);

        Result<StaffMember, StaffMember.Refusal> parsed = ProofScope.around(
                () -> StaffMember.parse(held(UserRole.NORMAL, bannedAt, null), UserRole.ADMIN, NOW));

        assertThat(parsed).isEqualTo(Result.err(new StaffMember.Restricted(new Restriction.Banned(bannedAt))));
    }

    @Test
    void staffMember_WhenTheHeldAccountIsTimedOut_AnswersTheTimeout() {
        Instant until = NOW.plusSeconds(60);

        Result<StaffMember, StaffMember.Refusal> parsed = ProofScope.around(
                () -> StaffMember.parse(held(UserRole.ADMIN, null, until), UserRole.ADMIN, NOW));

        assertThat(parsed).isEqualTo(Result.err(new StaffMember.Restricted(new Restriction.TimedOut(until))));
    }

    @Test
    void derivedProofs_WhenReadAfterTheirTransaction_Throw() {
        UnrestrictedMember member = ProofScope.around(() -> UnrestrictedMember.parse(
                held(UserRole.ADMIN, null, null), NOW).orElseThrow(refusal -> new IllegalStateException(refusal.toString())));
        StaffMember staff = ProofScope.around(() -> StaffMember.parse(
                held(UserRole.ADMIN, null, null), UserRole.ADMIN, NOW).orElseThrow(refusal -> new IllegalStateException(refusal.toString())));

        assertThatThrownBy(member::userId).isInstanceOf(IllegalStateException.class).hasMessageContaining(DEAD);
        assertThatThrownBy(staff::role).isInstanceOf(IllegalStateException.class).hasMessageContaining(DEAD);
    }

    private static HeldAccount held(UserRole role, @Nullable Instant bannedAt, @Nullable Instant timeoutUntil) {
        return Proofs.underLock(new LockRequest.Account(USER_ID, Mode.SHARED),
                witness -> HeldAccount.of(witness, USER_ID, role, bannedAt, timeoutUntil));
    }
}
