package org.danteplanner.backend.service;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.service.RestrictionCheckService;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.RecordingRestrictionCheck;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import org.danteplanner.backend.planner.api.Visibility;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.planner.service.PlannerEngagementService;
import org.mockito.ArgumentCaptor;

import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerStatus;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PublishedPlannerRow;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.moderation.repository.PlannerReportRepository;
import org.danteplanner.backend.moderation.service.PlannerReportService;
import org.danteplanner.backend.moderation.validation.ReportUniquenessValidator;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerModerationTargetAdapter;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import tools.jackson.databind.ObjectMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.planner.service.PlannerStatsService;
import org.danteplanner.backend.planner.exception.VoteAlreadyExistsException;
import org.danteplanner.backend.planner.dto.VoteResponse;
import org.danteplanner.backend.planner.entity.VoteType;

/**
 * Unit tests for PlannerEngagementService (immutable voting).
 */
@ExtendWith({MockitoExtension.class, ProofScope.class})
class PlannerEngagementServiceTest {

    private static final long PLANNER_OWNER_ID = 41L;

    private static final int RECOMMENDED_THRESHOLD = 10;

    private static final Instant NOW = Instant.parse("2026-11-26T00:00:00Z");

    @Mock
    private PlannerRepository plannerRepository;

    @Mock
    private PlannerVoteRepository plannerVoteRepository;

    @Mock
    private DomainEventRepository domainEventRepository;

    @Mock
    private PlannerStatsRepository statsRepository;

    @Mock
    private PlannerReportRepository reportRepository;

    private PlannerEngagementService engagementService;

    private FakeUsers users;

    private User testUser;

    @BeforeEach
    void setUp() {
        users = new FakeUsers();
        PlannerAccessGuard accessGuard = new PlannerAccessGuard(plannerRepository);

        engagementService = new PlannerEngagementService(
                plannerVoteRepository,
                new PlannerStatsService(statsRepository),
                new FakeAccountLocks(users),
                new RecordingRestrictionCheck(),
                new DomainEventRecorder(domainEventRepository, new ObjectMapper(), event -> { }),
                accessGuard,
                new PlannerReportService(reportRepository,
                        new PlannerModerationTargetAdapter(null, accessGuard), new ReportUniquenessValidator(),
                        new FakeAccountLocks(users), new RestrictionCheckService(Clock.fixed(NOW, ZoneOffset.UTC))),
                Clock.fixed(NOW, ZoneOffset.UTC),
                RECOMMENDED_THRESHOLD
        );

        testUser = users.add(TestDataFactory.unsavedUser(1L));
    }

    private static UnrestrictedMember votedBy(User voter) {
        return argThat(member -> member.userId() == voter.getId());
    }

    private TestDataFactory.PlannerBuilder testPlannerBuilder() {
        return TestDataFactory.planner(testUser)
                .title("Test Planner")
                .category("5F")
                .status(PlannerStatus.DRAFT)
                .content("{\"data\": \"test\"}")
                .schemaVersion(1)
                .contentVersion(6)
                .plannerType(PlannerType.MIRROR_DUNGEON);
    }

    @Nested
    class CastVoteImmutabilityTests {

        private StoredPlanner createPublishedPlanner() {
            return testPlannerBuilder().published(true).build();
        }

        @Test
        void castVote_WhenDuplicateVote_ThrowsException() {
            // Arrange
            StoredPlanner planner = createPublishedPlanner();
            UUID plannerId = planner.id();

            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerVoteRepository.insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW)))
                    .thenReturn(0);

            // Act & Assert
            assertRejected(() -> engagementService.castVote(testUser.getId(), plannerId, VoteType.UP))
                    .withCode("VOTE_ALREADY_EXISTS")
                    .isInstanceOfSatisfying(VoteAlreadyExistsException.class, exception -> {
                        assertThat(exception.getPlannerId()).isEqualTo(plannerId);
                        assertThat(exception.getUserId()).isEqualTo(testUser.getId());
                    });
            verify(statsRepository, never()).incrementUpvotes(any());
        }

        @Test
        void castVote_WhenFirstVote_CreatesVote() {
            // Arrange
            StoredPlanner planner = createPublishedPlanner();
            UUID plannerId = planner.id();

            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerVoteRepository.insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW)))
                    .thenReturn(1);
            AtomicInteger upvotes = new AtomicInteger(5);
            doAnswer(invocation -> upvotes.incrementAndGet()).when(statsRepository).incrementUpvotes(plannerId);
            when(statsRepository.upvotesOf(plannerId)).thenAnswer(invocation -> upvotes.get());

            // Act
            VoteResponse response =
                    engagementService.castVote(testUser.getId(), plannerId, VoteType.UP);

            // Assert
            assertThat(response.upvoteCount()).isEqualTo(6);
            assertThat(response.hasUpvoted()).isTrue();
            verify(plannerVoteRepository).insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW));
        }

        @Test
        void castVote_WhenCrossingTheThreshold_RecordsTheRecommendedEvent() {
            StoredPlanner planner = createPublishedPlanner();
            UUID plannerId = planner.id();

            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerVoteRepository.insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW))).thenReturn(1);
            when(statsRepository.upvotesOf(plannerId)).thenReturn(RECOMMENDED_THRESHOLD);
            when(statsRepository.trySetRecommendedNotified(plannerId, RECOMMENDED_THRESHOLD))
                    .thenReturn(1);
            when(domainEventRepository.insert(any(DomainEvent.class))).thenAnswer(invocation -> {
                DomainEvent row = invocation.getArgument(0);
                ReflectionTestUtils.setField(row, "id", 1L);
                return row;
            });

            engagementService.castVote(testUser.getId(), plannerId, VoteType.UP);

            ArgumentCaptor<DomainEvent> recorded = ArgumentCaptor.forClass(DomainEvent.class);
            verify(domainEventRepository).insert(recorded.capture());
            assertThat(recorded.getValue().getEventType()).isEqualTo(DomainEventType.PLANNER_RECOMMENDED);
            assertThat(recorded.getValue().getAggregateId()).isEqualTo(plannerId);
            assertThat(recorded.getValue().getPayload()).isEqualTo("{\"ownerId\":" + planner.userId() + "}");
        }

        @Test
        void castVote_WhenAnotherVoteAlreadyLatched_RecordsNothing() {
            StoredPlanner planner = createPublishedPlanner();
            UUID plannerId = planner.id();

            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerVoteRepository.insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW))).thenReturn(1);
            when(statsRepository.upvotesOf(plannerId)).thenReturn(RECOMMENDED_THRESHOLD);
            when(statsRepository.trySetRecommendedNotified(plannerId, RECOMMENDED_THRESHOLD))
                    .thenReturn(0);

            engagementService.castVote(testUser.getId(), plannerId, VoteType.UP);

            verifyNoInteractions(domainEventRepository);
        }

        @Test
        void castVote_WhenBelowTheThreshold_RecordsNothing() {
            StoredPlanner planner = createPublishedPlanner();
            UUID plannerId = planner.id();

            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerVoteRepository.insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW))).thenReturn(1);
            when(statsRepository.upvotesOf(plannerId)).thenReturn(RECOMMENDED_THRESHOLD - 1);

            engagementService.castVote(testUser.getId(), plannerId, VoteType.UP);

            verifyNoInteractions(domainEventRepository);
        }

        @Test
        void castVote_WhenAboveTheThreshold_RecordsNothing() {
            StoredPlanner planner = createPublishedPlanner();
            UUID plannerId = planner.id();

            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerVoteRepository.insertIgnore(votedBy(testUser), eq(plannerId), eq("UP"), eq(NOW))).thenReturn(1);
            when(statsRepository.upvotesOf(plannerId)).thenReturn(RECOMMENDED_THRESHOLD + 1);

            engagementService.castVote(testUser.getId(), plannerId, VoteType.UP);

            verify(statsRepository, never()).trySetRecommendedNotified(plannerId, RECOMMENDED_THRESHOLD);
        }
    }

    @Test
    void reportPlanner_WhenCalled_CreatesTheReportForTheReporterAndPlanner() {
        UUID plannerId = UUID.randomUUID();
        when(plannerRepository.findThread(plannerId))
                .thenReturn(Optional.of(new PlannerThread(plannerId, PLANNER_OWNER_ID, Visibility.SHOWN)));

        engagementService.reportPlanner(testUser.getId(), plannerId);

        ArgumentCaptor<UnrestrictedMember> reporter = ArgumentCaptor.forClass(UnrestrictedMember.class);
        verify(reportRepository).insert(reporter.capture(), eq(plannerId));
        assertThat(reporter.getValue().userId()).isEqualTo(testUser.getId());
    }
}
