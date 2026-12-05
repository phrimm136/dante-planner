package org.danteplanner.backend.moderation.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.exception.ModerationForbiddenException;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.UserBannedException;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.UserTimedOutException;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.service.UsersApiAdapter;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.danteplanner.backend.support.Rejections.assertRejected;

/**
 * The authority checks every account restriction resolves through.
 */
@ExtendWith(ProofScope.class)
class ModerationPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");

    private final FakeUsers users = new FakeUsers();

    private final ModerationPolicy policy = new ModerationPolicy(new FakeAccountLocks(users),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void requireActor_WhenActorRankTooLow_ThrowsModerationForbidden() {
        User moderator = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));

        assertThatThrownBy(() -> policy.requireActor(moderator.getId(), ModerationActionType.BAN))
                .isInstanceOf(ModerationForbiddenException.class)
                .hasMessage("Only administrators can ban users");
    }

    @Test
    void requireActor_WhenTheHeldRoleReachesTheAction_AnswersTheStaffMember() {
        User moderator = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));

        assertThat(policy.requireActor(moderator.getId(), ModerationActionType.DELETE_COMMENT).userId())
                .isEqualTo(moderator.getId());
    }

    @Test
    void requireActor_WhenTheActorIsBanned_RefusesWithTheBan() {
        User moderator = TestDataFactory.unsavedUser(UserRole.MODERATOR);
        TestDataFactory.ban(moderator, NOW.minus(1, ChronoUnit.HOURS), null);
        users.add(moderator);

        assertRejected(() -> policy.requireActor(moderator.getId(), ModerationActionType.DELETE_PLANNER))
                .isInstanceOf(UserBannedException.class)
                .withCode("USER_BANNED");
    }

    @Test
    void requireActor_WhenTheActorIsTimedOut_RefusesWithTheTimeout() {
        User admin = TestDataFactory.unsavedUser(UserRole.ADMIN);
        TestDataFactory.timeOut(admin, NOW.plus(1, ChronoUnit.HOURS));
        users.add(admin);

        assertRejected(() -> policy.requireActor(admin.getId(), ModerationActionType.BAN))
                .isInstanceOf(UserTimedOutException.class)
                .withCode("USER_TIMED_OUT");
    }

    @Test
    void requireActor_WhenTheActorIsBannedAndBelowTheRank_RefusesWithTheBanFirst() {
        User demoted = TestDataFactory.unsavedUser(UserRole.NORMAL);
        TestDataFactory.ban(demoted, NOW.minus(1, ChronoUnit.HOURS), null);
        users.add(demoted);

        assertRejected(() -> policy.requireActor(demoted.getId(), ModerationActionType.TIMEOUT))
                .withCode("USER_BANNED");
    }

    @Test
    void requireActor_WhenTheActorIsDeactivated_RefusesAsForbidden() {
        User moderator = TestDataFactory.unsavedUser(UserRole.MODERATOR);
        TestDataFactory.softDelete(moderator, NOW.minus(1, ChronoUnit.HOURS), NOW.plus(30, ChronoUnit.DAYS));
        users.add(moderator);

        assertRejected(() -> policy.requireActor(moderator.getId(), ModerationActionType.UNHIDE_FROM_RECOMMENDED))
                .isInstanceOf(ModerationForbiddenException.class)
                .withCode("FORBIDDEN");
    }

    @Test
    void requireActor_WhenTheActorHasNoRow_RefusesAsForbidden() {
        assertRejected(() -> policy.requireActor(Long.MAX_VALUE, ModerationActionType.UNPUBLISH_PLANNER))
                .isInstanceOf(ModerationForbiddenException.class)
                .withCode("FORBIDDEN");
    }

    @Test
    void requireCanRestrict_WhenTargetOfEqualRank_ThrowsModerationForbidden() {
        User moderator = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));
        User target = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));

        assertThatThrownBy(() -> policy.requireCanRestrict(Proofs.staffMember(users.findById(moderator.getId())),
                Proofs.ownedAccount(users.findById(target.getId())), ModerationActionType.TIMEOUT))
                .isInstanceOf(ModerationForbiddenException.class)
                .hasMessage("Cannot timeout a user of equal or higher rank");
    }

    @Test
    void admit_WhenTheHeldAdminIsUnrestricted_AnswersTheStaffMember() {
        User admin = users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));

        assertThat(policy.admit(held(admin), UserRole.ADMIN).userId()).isEqualTo(admin.getId());
    }

    @Test
    void admit_WhenTheHeldActorRanksBelowTheMinimum_RefusesAsTheRouteDoes() {
        User moderator = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));

        assertRejected(() -> policy.admit(held(moderator), UserRole.ADMIN))
                .isInstanceOf(ModerationForbiddenException.class)
                .withCode("FORBIDDEN")
                .satisfies(refusal -> assertThat(refusal.getMessage())
                        .isEqualTo("Only administrators can access this route"));
    }

    @Test
    void admit_WhenTheHeldAdminIsBanned_RefusesWithTheBan() {
        User admin = TestDataFactory.unsavedUser(UserRole.ADMIN);
        TestDataFactory.ban(admin, NOW.minus(1, ChronoUnit.HOURS), null);
        users.add(admin);

        assertRejected(() -> policy.admit(held(admin), UserRole.ADMIN)).withCode("USER_BANNED");
    }

    @Test
    void admit_WhenTheHeldAdminIsTimedOut_RefusesWithTheTimeout() {
        User admin = TestDataFactory.unsavedUser(UserRole.ADMIN);
        TestDataFactory.timeOut(admin, NOW.plus(1, ChronoUnit.HOURS));
        users.add(admin);

        assertRejected(() -> policy.admit(held(admin), UserRole.ADMIN)).withCode("USER_TIMED_OUT");
    }

    @Test
    void admit_WhenTheActorIsInactive_RefusesAsForbidden() {
        assertRejected(() -> policy.admit(new HoldOutcome.Inactive(), UserRole.ADMIN))
                .isInstanceOf(ModerationForbiddenException.class)
                .withCode("FORBIDDEN");
    }

    private HoldOutcome held(User user) {
        return new HoldOutcome.Held(Proofs.heldAccount(UsersApiAdapter.toSummary(user)));
    }

    @Test
    void requireActor_WhenTheActionHasNoAuthority_ThrowsIllegalArgument() {
        User admin = users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));

        assertThatThrownBy(() -> policy.requireActor(admin.getId(), ModerationActionType.PROMOTE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Not a moderator action: PROMOTE");
    }
}
