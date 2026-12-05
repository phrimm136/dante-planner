package org.danteplanner.backend.moderation;

import org.danteplanner.backend.moderation.service.UserModerationService.RestrictedAccount;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.moderation.service.ModerationAuditService;
import org.danteplanner.backend.moderation.service.ModerationPolicy;
import org.danteplanner.backend.moderation.service.UserModerationService;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UserService;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.moderation.api.StaffMember;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.danteplanner.backend.support.Rejections.assertRejected;

/**
 * Unit tests for UserModerationService.
 *
 * <p>Tests the timeout and ban safeguards: who may restrict whom, and what the restriction
 * writes to the user row.</p>
 */
@ExtendWith({MockitoExtension.class, ProofScope.class})
class UserModerationServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private ModerationActionRepository moderationActionRepository;

    @Mock
    private DomainEventRepository domainEventRepository;

    private static final Long ACTION_ID = 41L;

    private final FakeUsers users = new FakeUsers();
    private final FakeAccountLocks accountLocks = new FakeAccountLocks(users);

    private UserModerationService moderationService;

    private User adminUser;
    private User moderatorUser;
    private User normalUser;

    @BeforeEach
    void setUp() {
        moderationService = new UserModerationService(new UserService(userRepository, null, null, null, null, null, Clock.systemUTC()),
                accountLocks, new ModerationAuditService(moderationActionRepository),
                new DomainEventRecorder(domainEventRepository, new ObjectMapper(), event -> { }),
                new ModerationPolicy(accountLocks, Clock.systemUTC()), Clock.systemUTC());

        adminUser = users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));

        moderatorUser = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));

        normalUser = users.add(TestDataFactory.unsavedUser(UserRole.NORMAL));
    }

    @Test
    void record_WhenTimeoutIsAudited_CarriesItsMinutes() {
        givenTheActionInsertAssignsAnId();
        new ModerationAuditService(moderationActionRepository).record(staff(adminUser), "target",
                new ModerationAuditService.Suspension.Timeout(60, "spam"));

        assertThat(persistedAction().getDurationMinutes()).isEqualTo(60);
    }

    @Test
    void record_WhenBanIsAudited_CarriesNoMinutes() {
        givenTheActionInsertAssignsAnId();
        new ModerationAuditService(moderationActionRepository).record(staff(adminUser), "target",
                new ModerationAuditService.Suspension.Ban("abuse"));

        assertThat(persistedAction().getDurationMinutes()).isNull();
    }

    @Test
    void record_WhenTheActionKindCarriesNoReason_StoresTheEmptyString() {
        new ModerationAuditService(moderationActionRepository).record(staff(adminUser), "planner-uuid",
                ModerationActionType.UNPUBLISH_PLANNER, ModerationTargetType.PLANNER);

        assertThat(persistedAction().getReason()).isEqualTo("");
    }

    private void givenTheActionInsertAssignsAnId() {
        when(moderationActionRepository.insert(any(StaffMember.class), any(ModerationAction.ModerationActionBuilder.class)))
                .thenAnswer(invocation -> {
                    StaffMember actor = invocation.getArgument(0);
                    ModerationAction.ModerationActionBuilder builder = invocation.getArgument(1);
                    ModerationAction action = builder.actorId(actor.userId()).build();
                    ReflectionTestUtils.setField(action, "id", ACTION_ID);
                    return action;
                });
    }

    private void givenTheEventInsertAssignsAnId() {
        when(domainEventRepository.insert(any(DomainEvent.class))).thenAnswer(invocation -> {
            DomainEvent event = invocation.getArgument(0);
            ReflectionTestUtils.setField(event, "id", 1L);
            return event;
        });
    }

    private DomainEvent recordedEvent() {
        ArgumentCaptor<DomainEvent> captor = ArgumentCaptor.forClass(DomainEvent.class);
        verify(domainEventRepository).insert(captor.capture());
        return captor.getValue();
    }

    private ModerationAction persistedAction() {
        ArgumentCaptor<StaffMember> actor = ArgumentCaptor.forClass(StaffMember.class);
        ArgumentCaptor<ModerationAction.ModerationActionBuilder> builder =
                ArgumentCaptor.forClass(ModerationAction.ModerationActionBuilder.class);
        verify(moderationActionRepository).insert(actor.capture(), builder.capture());
        return builder.getValue().actorId(actor.getValue().userId()).build();
    }

    private StaffMember staff(User user) {
        return Proofs.staffMember(users.findById(user.getId()));
    }

    private static OwnedAccount owned(User user) {
        return argThat(account -> account.userId() == user.getId());
    }

    @Nested
    class TimeoutUserTests {

        @Test
        void timeoutUser_WhenModeratorTimeoutsNormalUser_Succeeds() {
            // Arrange
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.timeOut(owned(normalUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.timeoutUser(moderatorUser.getId(), normalUser.getId(), 60, "Test timeout");

            // Assert
            assertThat(result.timeoutUntil()).isNotNull();

            assertThat(result.usernameSuffix()).isEqualTo(normalUser.getUsernameSuffix());
            assertThat(result.restriction()).isEqualTo(new Restriction.TimedOut(result.timeoutUntil()));
        }

        @Test
        void timeoutUser_WhenTheLockedTargetIsBannedAndTheLoadedRowIsNot_AnswersTheBan() {
            TestDataFactory.ban(normalUser, java.time.Instant.now(), adminUser.getId());
            User loadedBeforeTheBan = TestDataFactory.unsavedUser(UserRole.NORMAL);
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(loadedBeforeTheBan));
            when(userRepository.timeOut(owned(normalUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            RestrictedAccount result = moderationService.timeoutUser(moderatorUser.getId(), normalUser.getId(), 60, "Test timeout");

            assertThat(result.restriction()).isInstanceOf(Restriction.Banned.class);
        }

        @Test
        void timeoutUser_WhenAdminTimeoutsNormalUser_Succeeds() {
            // Arrange
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.timeOut(owned(normalUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.timeoutUser(adminUser.getId(), normalUser.getId(), 60, "Test timeout");

            // Assert
            assertThat(result.timeoutUntil()).isNotNull();
        }

        @Test
        void timeoutUser_WhenAdminTimeoutsModerator_Succeeds() {
            // Arrange
            when(userRepository.findByIdAndDeletedAtIsNull(moderatorUser.getId()))
                    .thenReturn(Optional.of(moderatorUser));
            when(userRepository.timeOut(owned(moderatorUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.timeoutUser(adminUser.getId(), moderatorUser.getId(), 60, "Test timeout");

            // Assert
            assertThat(result.timeoutUntil()).isNotNull();
        }

        @Test
        void timeoutUser_WhenTargetIsAdmin_ThrowsException() {
            // Arrange
            User targetAdmin = users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));

            // Act & Assert
            assertRejected(() -> moderationService.timeoutUser(adminUser.getId(), targetAdmin.getId(), 60, "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Cannot timeout a user of equal or higher rank"));
            verify(userRepository, never()).timeOut(any(), any(), any());
        }

        @Test
        void timeoutUser_WhenModeratorTimeoutsModerator_ThrowsException() {
            // Arrange
            User otherModerator = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));

            // Act & Assert
            assertRejected(() -> moderationService.timeoutUser(moderatorUser.getId(), otherModerator.getId(), 60,
                    "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Cannot timeout a user of equal or higher rank"));
            verify(userRepository, never()).timeOut(any(), any(), any());
        }

        @Test
        void timeoutUser_WhenNonExistentActor_RefusesAsForbiddenLikeTheRoute() {
            // Arrange
            Long nonExistentId = 999L;

            // Act & Assert
            assertRejected(() -> moderationService.timeoutUser(nonExistentId, normalUser.getId(), 60, "Test"))
                    .withCode("FORBIDDEN");
        }

        @Test
        void timeoutUser_WhenNonExistentTarget_ThrowsUserNotFoundException() {
            // Arrange
            Long nonExistentId = 999L;

            // Act & Assert
            assertRejected(() -> moderationService.timeoutUser(moderatorUser.getId(), nonExistentId, 60, "Test"))
                    .withCode("USER_NOT_FOUND");
        }

        @Test
        void timeoutUser_WhenADeactivatedModeratorBelowAMissingTargetActs_RefusesAsForbiddenLikeTheRoute() {
            TestDataFactory.softDelete(moderatorUser, java.time.Instant.now(), java.time.Instant.now().plusSeconds(86400));

            assertRejected(() -> moderationService.timeoutUser(moderatorUser.getId(), Long.MAX_VALUE, 60, "Test"))
                    .withCode("FORBIDDEN");

            assertThat(accountLocks.taken()).containsExactly("hold " + moderatorUser.getId(), "own " + Long.MAX_VALUE);
        }

        @Test
        void timeoutUser_WhenTheModeratorTargetsThemselves_TakesOneLockAndRefusesByRank() {
            assertRejected(() -> moderationService.timeoutUser(moderatorUser.getId(), moderatorUser.getId(), 60, "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Cannot timeout a user of equal or higher rank"));

            assertThat(accountLocks.taken()).containsExactly("own " + moderatorUser.getId());
            verify(userRepository, never()).timeOut(any(), any(), any());
        }
    }

    @Nested
    class RemoveTimeoutTests {

        @Test
        void removeTimeout_WhenModeratorRemovesTimeout_Succeeds() {
            // Arrange
            TestDataFactory.timeOut(normalUser, java.time.Instant.now().plusSeconds(3600));
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.clearTimeout(owned(normalUser), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.removeTimeout(moderatorUser.getId(), normalUser.getId(), "Test clear timeout");

            // Assert
            assertThat(result.timeoutUntil()).isNull();
            assertThat(result.restriction()).isEqualTo(new Restriction.Active());
        }

        @Test
        void removeTimeout_WhenApplied_RecordsNoEvent() {
            TestDataFactory.timeOut(normalUser, java.time.Instant.now().plusSeconds(3600));
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.clearTimeout(owned(normalUser), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();

            moderationService.removeTimeout(moderatorUser.getId(), normalUser.getId(), "Test clear timeout");

            verifyNoInteractions(domainEventRepository);
        }

        @Test
        void removeTimeout_WhenTheTargetIsNotTimedOut_WritesNothingAuditsNothingAndAnswersTheClearedState() {
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));

            RestrictedAccount result = moderationService.removeTimeout(moderatorUser.getId(), normalUser.getId(), "Test");

            assertThat(result.timeoutUntil()).isNull();
            assertThat(result.restriction()).isEqualTo(new Restriction.Active());
            verify(userRepository, never()).clearTimeout(any(), any());
            verifyNoInteractions(moderationActionRepository, domainEventRepository);
        }

        @Test
        void removeTimeout_WhenTheLockedTargetIsBannedAndTheLoadedRowIsNot_AnswersTheBan() {
            java.time.Instant bannedAt = java.time.Instant.now();
            TestDataFactory.ban(normalUser, bannedAt, adminUser.getId());
            TestDataFactory.timeOut(normalUser, bannedAt.plusSeconds(3600));
            User loadedBeforeTheBan = TestDataFactory.unsavedUser(UserRole.NORMAL);
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(loadedBeforeTheBan));
            when(userRepository.clearTimeout(owned(normalUser), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();

            RestrictedAccount result = moderationService.removeTimeout(moderatorUser.getId(), normalUser.getId(), "Test");

            assertThat(result.restriction()).isEqualTo(new Restriction.Banned(bannedAt));
        }

        @Test
        void removeTimeout_WhenNonExistentTarget_ThrowsUserNotFoundException() {
            // Arrange
            Long nonExistentId = 999L;

            // Act & Assert
            assertRejected(() -> moderationService.removeTimeout(moderatorUser.getId(), nonExistentId, "Test"))
                    .withCode("USER_NOT_FOUND");
        }

        @Test
        void removeTimeout_WhenModeratorTargetsModerator_ThrowsException() {
            // Arrange
            User otherModerator = users.add(TestDataFactory.unsavedUser(UserRole.MODERATOR));
            TestDataFactory.timeOut(otherModerator, java.time.Instant.now().plusSeconds(3600));

            // Act & Assert
            assertRejected(() -> moderationService.removeTimeout(moderatorUser.getId(), otherModerator.getId(), "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Cannot clear the timeout of a user of equal or higher rank"));
            verify(userRepository, never()).clearTimeout(any(), any());
        }

        @Test
        void removeTimeout_WhenActorIsNormalUser_ThrowsException() {
            // Arrange
            User target = users.add(TestDataFactory.unsavedUser(UserRole.NORMAL));
            TestDataFactory.timeOut(target, java.time.Instant.now().plusSeconds(3600));

            // Act & Assert
            assertRejected(() -> moderationService.removeTimeout(normalUser.getId(), target.getId(), "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Only moderators can clear timeouts"));
            verify(userRepository, never()).clearTimeout(any(), any());
        }
    }

    @Nested
    class BanUserTests {

        @Test
        void banUser_WhenAdminBansNormalUser_Succeeds() {
            // Arrange
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.ban(owned(normalUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.banUser(adminUser.getId(), normalUser.getId(), "Test ban reason");

            // Assert
            assertThat(result.restriction()).isInstanceOf(Restriction.Banned.class);

            ModerationAction action = persistedAction();
            assertThat(action.getActionType()).isEqualTo(ModerationActionType.BAN);
            assertThat(action.getTargetType()).isEqualTo(ModerationTargetType.USER);
            assertThat(action.getActorId()).isEqualTo(adminUser.getId());
            assertThat(action.getReason()).isEqualTo("Test ban reason");

            DomainEvent event = recordedEvent();
            assertThat(event.getEventType()).isEqualTo(DomainEventType.ACCOUNT_SUSPENDED);
            assertThat(event.getAggregateId()).isEqualTo(normalUser.getPublicId());
            assertThat(new ObjectMapper().readTree(event.getPayload())).isEqualTo(new ObjectMapper().readTree(
                    "{\"userId\":" + normalUser.getId() + ",\"actionId\":" + ACTION_ID + "}"));
        }

        @Test
        void banUser_WhenAdminBansModerator_Succeeds() {
            // Arrange
            when(userRepository.findByIdAndDeletedAtIsNull(moderatorUser.getId()))
                    .thenReturn(Optional.of(moderatorUser));
            when(userRepository.ban(owned(moderatorUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.banUser(adminUser.getId(), moderatorUser.getId(), "Test ban reason");

            // Assert
            assertThat(result.restriction()).isInstanceOf(Restriction.Banned.class);

            ModerationAction action = persistedAction();
            assertThat(action.getActionType()).isEqualTo(ModerationActionType.BAN);
            assertThat(action.getActorId()).isEqualTo(adminUser.getId());
            assertThat(action.getReason()).isEqualTo("Test ban reason");
        }

        @Test
        void banUser_WhenTargetIsAdmin_ThrowsException() {
            // Arrange
            User targetAdmin = users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));

            // Act & Assert
            assertRejected(() -> moderationService.banUser(adminUser.getId(), targetAdmin.getId(), "Reason"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Cannot ban a user of equal or higher rank"));
            verify(userRepository, never()).ban(any(), any(), any());
            verifyNoInteractions(domainEventRepository);
        }

        @Test
        void banUser_WhenTheLockedTargetIsTimedOutAndTheLoadedRowIsNot_AnswersTheTimeout() {
            java.time.Instant until = java.time.Instant.now().plusSeconds(3600);
            TestDataFactory.timeOut(normalUser, until);
            User loadedBeforeTheTimeout = TestDataFactory.unsavedUser(UserRole.NORMAL);
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(loadedBeforeTheTimeout));
            when(userRepository.ban(owned(normalUser), any(), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();
            givenTheEventInsertAssignsAnId();

            RestrictedAccount result = moderationService.banUser(adminUser.getId(), normalUser.getId(), "Reason");

            assertThat(result.timeoutUntil()).isEqualTo(until);
        }

        @Test
        void banUser_WhenModeratorBansUser_ThrowsException() {
            // Arrange

            // Act & Assert
            assertRejected(() -> moderationService.banUser(moderatorUser.getId(), normalUser.getId(), "Reason"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage()).contains("Only administrators can ban"));
            verify(userRepository, never()).ban(any(), any(), any());
        }
    }

    @Nested
    class UnbanUserTests {

        @Test
        void unbanUser_WhenAdminUnbansUser_Succeeds() {
            // Arrange
            TestDataFactory.ban(normalUser, java.time.Instant.now(), adminUser.getId());
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.unban(owned(normalUser), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();

            // Act
            RestrictedAccount result = moderationService.unbanUser(adminUser.getId(), normalUser.getId(), "Test unban");

            // Assert
            assertThat(result.restriction()).isEqualTo(new Restriction.Active());

            ModerationAction action = persistedAction();
            assertThat(action.getActionType()).isEqualTo(ModerationActionType.UNBAN);
            assertThat(action.getTargetType()).isEqualTo(ModerationTargetType.USER);
            assertThat(action.getActorId()).isEqualTo(adminUser.getId());
        }

        @Test
        void unbanUser_WhenApplied_RecordsNoEvent() {
            TestDataFactory.ban(normalUser, java.time.Instant.now(), adminUser.getId());
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));
            when(userRepository.unban(owned(normalUser), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();

            moderationService.unbanUser(adminUser.getId(), normalUser.getId(), "Test unban");

            verifyNoInteractions(domainEventRepository);
        }

        @Test
        void unbanUser_WhenTheTargetIsNotBanned_WritesNothingAuditsNothingAndAnswersTheLiftedState() {
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(normalUser));

            RestrictedAccount result = moderationService.unbanUser(adminUser.getId(), normalUser.getId(), "Test");

            assertThat(result.restriction()).isEqualTo(new Restriction.Active());
            verify(userRepository, never()).unban(any(), any());
            verifyNoInteractions(moderationActionRepository, domainEventRepository);
        }

        @Test
        void unbanUser_WhenTheLockedTargetIsTimedOutAndTheLoadedRowIsNot_AnswersTheTimeout() {
            java.time.Instant until = java.time.Instant.now().plusSeconds(3600);
            TestDataFactory.ban(normalUser, java.time.Instant.now(), adminUser.getId());
            TestDataFactory.timeOut(normalUser, until);
            User loadedBeforeTheTimeout = TestDataFactory.unsavedUser(UserRole.NORMAL);
            when(userRepository.findByIdAndDeletedAtIsNull(normalUser.getId()))
                    .thenReturn(Optional.of(loadedBeforeTheTimeout));
            when(userRepository.unban(owned(normalUser), any())).thenReturn(1);
            givenTheActionInsertAssignsAnId();

            RestrictedAccount result = moderationService.unbanUser(adminUser.getId(), normalUser.getId(), "Test");

            assertThat(result.restriction()).isEqualTo(new Restriction.TimedOut(until));
            assertThat(result.timeoutUntil()).isEqualTo(until);
        }

        @Test
        void unbanUser_WhenModeratorUnbans_ThrowsException() {
            // Arrange

            // Act & Assert
            assertRejected(() -> moderationService.unbanUser(moderatorUser.getId(), normalUser.getId(), "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Only administrators can unban"));
        }

        @Test
        void unbanUser_WhenTargetIsAdmin_ThrowsException() {
            // Arrange
            User targetAdmin = users.add(TestDataFactory.unsavedUser(UserRole.ADMIN));
            TestDataFactory.ban(targetAdmin, java.time.Instant.now(), null);

            // Act & Assert
            assertRejected(() -> moderationService.unbanUser(adminUser.getId(), targetAdmin.getId(), "Test"))
                    .withCode("FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage())
                            .contains("Cannot unban a user of equal or higher rank"));
            verify(userRepository, never()).unban(any(), any());
        }
    }
}
