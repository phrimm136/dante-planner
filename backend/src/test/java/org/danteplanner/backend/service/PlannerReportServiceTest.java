package org.danteplanner.backend.service;

import org.danteplanner.backend.moderation.service.RestrictionCheckService;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.moderation.api.PriorReport;
import org.danteplanner.backend.planner.api.Visibility;
import org.danteplanner.backend.planner.api.PlannerThread;
import java.time.Clock;
import java.util.Optional;
import org.danteplanner.backend.moderation.service.PlannerReportService;
import org.danteplanner.backend.moderation.validation.ReportUniquenessValidator;
import org.danteplanner.backend.moderation.entity.PlannerReport;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.moderation.exception.ReportAlreadyExistsException;
import org.danteplanner.backend.moderation.repository.PlannerReportRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.IntegrityViolations;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.danteplanner.backend.support.Rejections.assertRejected;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.planner.service.PlannerModerationTargetAdapter;

/**
 * Unit tests for PlannerReportService.
 *
 * <p>Tests report creation and duplicate prevention logic in isolation using Mockito mocks.</p>
 */
@ExtendWith({MockitoExtension.class, ProofScope.class})
class PlannerReportServiceTest {

    private static final long PLANNER_OWNER_ID = 41L;

    @Mock
    private PlannerReportRepository reportRepository;

    @Mock
    private PlannerRepository plannerRepository;

    private PlannerReportService reportService;

    private User testUser;
    private UUID plannerId;

    @BeforeEach
    void setUp() {
        FakeUsers users = new FakeUsers();
        reportService = new PlannerReportService(reportRepository,
                new PlannerModerationTargetAdapter(null,
                        new PlannerAccessGuard(plannerRepository)),
                new ReportUniquenessValidator(), new FakeAccountLocks(users),
                new RestrictionCheckService(Clock.systemUTC()));

        testUser = users.add(TestDataFactory.unsavedUser(1L));

        plannerId = UUID.randomUUID();
    }

    @Nested
    class CreateReportTests {

        @Test
        void createReport_WhenNotReported_CreatesReport() {
            // Arrange
            when(plannerRepository.findThread(plannerId))
                .thenReturn(Optional.of(new PlannerThread(plannerId, PLANNER_OWNER_ID, Visibility.SHOWN)));
            when(reportRepository.existsByUserIdAndPlannerId(testUser.getId(), plannerId))
                    .thenReturn(false);
            when(reportRepository.insert(any(UnrestrictedMember.class), eq(plannerId)))
                    .thenAnswer(invocation -> new PlannerReport(testUser.getId(), plannerId));

            // Act
            reportService.createReport(testUser.getId(), plannerId);

            // Assert
            ArgumentCaptor<UnrestrictedMember> reporter = ArgumentCaptor.forClass(UnrestrictedMember.class);
            verify(reportRepository).insert(reporter.capture(), eq(plannerId));
            assertThat(reporter.getValue().userId()).isEqualTo(testUser.getId());
        }

        @Test
        void createReport_WhenAlreadyReported_ThrowsException() {
            // Arrange
            when(plannerRepository.findThread(plannerId))
                .thenReturn(Optional.of(new PlannerThread(plannerId, PLANNER_OWNER_ID, Visibility.SHOWN)));
            when(reportRepository.existsByUserIdAndPlannerId(testUser.getId(), plannerId))
                    .thenReturn(true);

            // Act & Assert
            assertRejected(() -> reportService.createReport(testUser.getId(), plannerId))
                    .withCode("REPORT_ALREADY_EXISTS")
                    .isInstanceOfSatisfying(ReportAlreadyExistsException.class, exception -> {
                        assertThat(exception.getPlannerId()).isEqualTo(plannerId);
                        assertThat(exception.getUserId()).isEqualTo(testUser.getId());
                    });
            verify(reportRepository, never()).insert(any(), any());
        }

        @Test
        void createReport_WhenAConcurrentReportWins_SurfacesTheConstraint() {
            DataIntegrityViolationException duplicate =
                    IntegrityViolations.duplicateEntry("planner_reports.uk_planner_report_user_planner");
            when(plannerRepository.findThread(plannerId))
                .thenReturn(Optional.of(new PlannerThread(plannerId, PLANNER_OWNER_ID, Visibility.SHOWN)));
            when(reportRepository.insert(any(UnrestrictedMember.class), any())).thenThrow(duplicate);

            assertThatThrownBy(() -> reportService.createReport(testUser.getId(), plannerId)).isSameAs(duplicate);
        }

        @Test
        void createReport_WhenPlannerMissingOrUnpublished_ThrowsException() {
            // Arrange
            UUID nonExistentId = UUID.randomUUID();
            when(plannerRepository.findThread(nonExistentId)).thenReturn(Optional.empty());

            // Act & Assert
            assertRejected(() -> reportService.createReport(testUser.getId(), nonExistentId))
                    .withCode("PLANNER_NOT_FOUND");

            verify(reportRepository, never()).existsByUserIdAndPlannerId(any(), any());
            verify(reportRepository, never()).insert(any(), any());
        }
    }

    @Nested
    class PriorReportOfTests {

        @Test
        void priorReportOf_WhenReported_ReturnsFiled() {
            // Arrange
            when(reportRepository.existsByUserIdAndPlannerId(testUser.getId(), plannerId))
                    .thenReturn(true);

            // Act
            PriorReport result = reportService.priorReportOf(testUser.getId(), plannerId);

            // Assert
            assertThat(result).isEqualTo(PriorReport.FILED);
        }

        @Test
        void priorReportOf_WhenNotReported_ReturnsNone() {
            // Arrange
            when(reportRepository.existsByUserIdAndPlannerId(testUser.getId(), plannerId))
                    .thenReturn(false);

            // Act
            PriorReport result = reportService.priorReportOf(testUser.getId(), plannerId);

            // Assert
            assertThat(result).isEqualTo(PriorReport.NONE);
        }

        @Test
        void priorReportOf_WhenCalled_ChecksCorrectIds() {
            // Arrange
            Long userId = 42L;
            UUID specificPlannerId = UUID.randomUUID();
            when(reportRepository.existsByUserIdAndPlannerId(userId, specificPlannerId))
                    .thenReturn(true);

            // Act
            reportService.priorReportOf(userId, specificPlannerId);

            // Assert
            verify(reportRepository).existsByUserIdAndPlannerId(userId, specificPlannerId);
        }
    }
}
