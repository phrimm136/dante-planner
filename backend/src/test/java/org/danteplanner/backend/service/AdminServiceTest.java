package org.danteplanner.backend.service;

import org.danteplanner.backend.admin.service.AdminService;
import org.danteplanner.backend.user.api.UserSummary;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.UserMiss;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.FakeUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.danteplanner.backend.support.Rejections.assertRejected;
import static org.mockito.Mockito.verifyNoInteractions;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.moderation.service.ModerationAuditService;
import org.danteplanner.backend.moderation.service.ModerationPolicy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import static org.mockito.ArgumentMatchers.any;
import org.danteplanner.backend.support.TestDataFactory;

/**
 * Unit tests for AdminService.
 *
 * <p>Tests role change safeguards.</p>
 */
@ExtendWith({MockitoExtension.class, ProofScope.class})
class AdminServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T00:00:00Z");

    private final FakeUsers users = new FakeUsers();

    private final FakeAccountLocks accountLocks = new FakeAccountLocks(users);

    @Mock
    private ModerationActionRepository moderationActionRepository;

    private AdminService adminService;

    private User adminUser;
    private User moderatorUser;
    private User normalUser;

    @BeforeEach
    void setUp() {
        adminService = new AdminService(users, accountLocks,
                new ModerationPolicy(accountLocks, Clock.fixed(NOW, ZoneOffset.UTC)),
                new ModerationAuditService(moderationActionRepository));

        adminUser = TestDataFactory.unsavedUser(UserRole.ADMIN);

        moderatorUser = TestDataFactory.unsavedUser(UserRole.MODERATOR);

        normalUser = TestDataFactory.unsavedUser(UserRole.NORMAL);

        users.add(adminUser);
        users.add(moderatorUser);
        users.add(normalUser);
    }

    @Nested
    class ChangeRoleTests {

        @Test
        void changeRole_WhenAdminPromotesToModerator_Succeeds() {
            // Act
            UserSummary result = adminService.changeRole(adminUser.getId(), normalUser.getId(), UserRole.MODERATOR);

            // Assert
            assertThat(result.role()).isEqualTo(UserRole.MODERATOR);
        }

        @Test
        void changeRole_WhenAdminDemotesModerator_Succeeds() {
            // Act
            UserSummary result = adminService.changeRole(adminUser.getId(), moderatorUser.getId(), UserRole.NORMAL);

            // Assert
            assertThat(result.role()).isEqualTo(UserRole.NORMAL);
        }

        @Test
        void changeRole_WhenTheActorsIdIsAboveTheTargets_LocksTheTargetFirstAndSucceeds() {
            User laterAdmin = TestDataFactory.unsavedUser(UserRole.ADMIN);
            users.add(laterAdmin);

            UserSummary result = adminService.changeRole(laterAdmin.getId(), normalUser.getId(), UserRole.MODERATOR);

            assertThat(result.role()).isEqualTo(UserRole.MODERATOR);
            assertThat(accountLocks.taken()).containsExactly("own " + normalUser.getId(), "hold " + laterAdmin.getId());
        }

        @Test
        void changeRole_WhenTheRoleIsUnchanged_RefusesWithoutAudit() {
            assertRejected(() -> adminService.changeRole(adminUser.getId(), normalUser.getId(), UserRole.NORMAL))
                    .withCode("ROLE_UNCHANGED");

            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenTheActorIsAModerator_RefusesAsTheRouteDoesBeforeTheWrite() {
            assertRejected(() -> adminService.changeRole(moderatorUser.getId(), normalUser.getId(),
                    UserRole.MODERATOR))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .isEqualTo("Only administrators can access this route"));

            assertThat(roleOf(normalUser)).isEqualTo(UserRole.NORMAL);
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenTheAdminIsBanned_RefusesWithTheBanAndKeepsTheRole() {
            User banned = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.ban(banned, NOW.minus(1, ChronoUnit.HOURS), null);
            users.add(banned);

            assertRejected(() -> adminService.changeRole(banned.getId(), normalUser.getId(), UserRole.MODERATOR))
                    .withCode("USER_BANNED");

            assertThat(roleOf(normalUser)).isEqualTo(UserRole.NORMAL);
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenTheAdminIsTimedOut_RefusesWithTheTimeoutAndKeepsTheRole() {
            User timedOut = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.timeOut(timedOut, NOW.plus(1, ChronoUnit.HOURS));
            users.add(timedOut);

            assertRejected(() -> adminService.changeRole(timedOut.getId(), normalUser.getId(), UserRole.MODERATOR))
                    .withCode("USER_TIMED_OUT");

            assertThat(roleOf(normalUser)).isEqualTo(UserRole.NORMAL);
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenTheAdminIsDeactivated_RefusesAsForbiddenAndKeepsTheRole() {
            User deactivated = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.softDelete(deactivated, NOW.minus(1, ChronoUnit.HOURS), NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivated);

            assertRejected(() -> adminService.changeRole(deactivated.getId(), normalUser.getId(),
                    UserRole.MODERATOR))
                    .withCode("FORBIDDEN");

            assertThat(roleOf(normalUser)).isEqualTo(UserRole.NORMAL);
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenTheDeactivatedAdminChangesTheirOwnRole_TakesOneLockAndRefusesAsForbidden() {
            User deactivated = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.softDelete(deactivated, NOW.minus(1, ChronoUnit.HOURS), NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivated);

            assertRejected(() -> adminService.changeRole(deactivated.getId(), deactivated.getId(),
                    UserRole.MODERATOR))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .isEqualTo("Only administrators can access this route"));

            assertThat(accountLocks.taken()).containsExactly("own " + deactivated.getId());
            assertThat(deactivated.getRole()).isEqualTo(UserRole.ADMIN);
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenADeactivatedAdminBelowAMissingTargetActs_RefusesAsForbidden() {
            User deactivated = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.softDelete(deactivated, NOW.minus(1, ChronoUnit.HOURS), NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivated);

            assertRejected(() -> adminService.changeRole(deactivated.getId(), Long.MAX_VALUE, UserRole.MODERATOR))
                    .withCode("FORBIDDEN");

            assertThat(accountLocks.taken()).containsExactly("hold " + deactivated.getId(), "own " + Long.MAX_VALUE);
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenADeactivatedAdminAboveAMissingTargetActs_RefusesAsForbidden() {
            User deactivated = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.softDelete(deactivated, NOW.minus(1, ChronoUnit.HOURS), NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivated);

            assertRejected(() -> adminService.changeRole(deactivated.getId(), 0L, UserRole.MODERATOR))
                    .withCode("FORBIDDEN");

            assertThat(accountLocks.taken()).containsExactly("own 0", "hold " + deactivated.getId());
            verifyNoInteractions(moderationActionRepository);
        }

        @Test
        void changeRole_WhenADeactivatedAdminTargetsADeactivatedUser_RefusesAsForbidden() {
            User deactivated = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.softDelete(deactivated, NOW.minus(1, ChronoUnit.HOURS), NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivated);
            User deactivatedTarget = TestDataFactory.unsavedUser(UserRole.NORMAL);
            TestDataFactory.softDelete(deactivatedTarget, NOW.minus(1, ChronoUnit.HOURS),
                    NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivatedTarget);

            assertRejected(() -> adminService.changeRole(deactivated.getId(), deactivatedTarget.getId(),
                    UserRole.MODERATOR))
                    .withCode("FORBIDDEN");
        }

        @Test
        void changeRole_WhenAHealthyAdminTargetsAMissingUserAboveThem_ThrowsUserNotFoundException() {
            assertRejected(() -> adminService.changeRole(adminUser.getId(), Long.MAX_VALUE, UserRole.MODERATOR))
                    .withCode("USER_NOT_FOUND");

            assertThat(accountLocks.taken()).containsExactly("hold " + adminUser.getId(), "own " + Long.MAX_VALUE);
        }

        @Test
        void changeRole_WhenAHealthyAdminTargetsADeactivatedUser_ThrowsUserNotFoundException() {
            User deactivatedTarget = TestDataFactory.unsavedUser(UserRole.NORMAL);
            TestDataFactory.softDelete(deactivatedTarget, NOW.minus(1, ChronoUnit.HOURS),
                    NOW.plus(30, ChronoUnit.DAYS));
            users.add(deactivatedTarget);

            assertRejected(() -> adminService.changeRole(adminUser.getId(), deactivatedTarget.getId(),
                    UserRole.MODERATOR))
                    .withCode("USER_NOT_FOUND");
        }

        @Test
        void changeRole_WhenAHealthyAdminPromotes_AuditsOnce() {
            adminService.changeRole(adminUser.getId(), normalUser.getId(), UserRole.MODERATOR);

            verify(moderationActionRepository, times(1)).insert(any(), any());
        }

        @Test
        void changeRole_WhenTheBannedAdminChangesTheirOwnRole_TakesOneLockAndRefusesWithTheBan() {
            User banned = TestDataFactory.unsavedUser(UserRole.ADMIN);
            TestDataFactory.ban(banned, NOW.minus(1, ChronoUnit.HOURS), null);
            users.add(banned);

            assertRejected(() -> adminService.changeRole(banned.getId(), banned.getId(), UserRole.MODERATOR))
                    .withCode("USER_BANNED");

            assertThat(accountLocks.taken()).containsExactly("own " + banned.getId());
            assertThat(roleOf(banned)).isEqualTo(UserRole.ADMIN);
        }

        @Test
        void changeRole_WhenDemotingOtherAdmin_Throws() {
            // Arrange - per spec: "Cannot modify role of users at equal or higher rank (unless self-demotion)"
            User otherAdmin = TestDataFactory.unsavedUser(UserRole.ADMIN);

            users.add(otherAdmin);

            // Act & Assert - admin cannot demote another admin (only self-demotion allowed)
            assertRejected(() -> adminService.changeRole(adminUser.getId(), otherAdmin.getId(), UserRole.MODERATOR))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage()).contains("equal or higher rank"));
            assertThat(otherAdmin.getRole()).isEqualTo(UserRole.ADMIN);
        }

        @Test
        void changeRole_WhenNonExistentActor_RefusesAsForbidden() {
            Long nonExistentId = 999L;

            assertRejected(() -> adminService.changeRole(nonExistentId, normalUser.getId(), UserRole.MODERATOR))
                    .withCode("FORBIDDEN");
        }

        @Test
        void changeRole_WhenNonExistentTarget_ThrowsUserNotFoundException() {
            Long nonExistentId = 999L;

            // Act & Assert
            assertRejected(() -> adminService.changeRole(adminUser.getId(), nonExistentId, UserRole.MODERATOR))
                    .withCode("USER_NOT_FOUND");

            assertThat(accountLocks.taken()).containsExactly("own 999", "hold " + adminUser.getId());
        }

        @Test
        void changeRole_WhenAdminSelfDemotion_Succeeds() {
            users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));

            // Act
            UserSummary result = adminService.changeRole(adminUser.getId(), adminUser.getId(), UserRole.MODERATOR);

            // Assert
            assertThat(result.role()).isEqualTo(UserRole.MODERATOR);
        }
    }

    @Nested
    class GetUserRoleTests {

        @Test
        void getUserRole_WhenUserExists_ReturnsRole() {
            // Act
            UserRole result = adminService.getUserRole(adminUser.getId()).value();

            // Assert
            assertThat(result).isEqualTo(UserRole.ADMIN);
        }

        @Test
        void getUserRole_WhenUserNotFound_ThrowsException() {
            // Arrange
            Long nonExistentId = 999L;

            // Act & Assert
            assertRejected(() -> adminService.getUserRole(nonExistentId)).withCode("USER_NOT_FOUND");
        }

        @Test
        void getUserRole_WhenUserExists_ScopesThatUser() {
            assertThat(adminService.getUserRole(adminUser.getId()).scopes())
                    .containsExactly(new FreshnessScope.User(adminUser.getId()));
        }

        @Test
        void getUserRole_WhenUserNotFound_ThrowsAMissScopedToThatUser() {
            assertRejected(() -> adminService.getUserRole(999L))
                    .isInstanceOfSatisfying(UserMiss.class, miss -> assertThat(miss.scopes())
                            .containsExactly(new FreshnessScope.User(999L)));
        }
    }

    private UserRole roleOf(User user) {
        return users.findById(user.getId()).role();
    }
}
