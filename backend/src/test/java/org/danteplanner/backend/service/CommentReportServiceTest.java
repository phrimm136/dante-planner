package org.danteplanner.backend.service;

import org.danteplanner.backend.moderation.service.RestrictionCheckService;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.CommentRows;
import org.danteplanner.backend.comment.repository.CommentRow;
import org.danteplanner.backend.moderation.service.CommentReportService;
import org.danteplanner.backend.moderation.validation.ReportUniquenessValidator;
import org.mockito.ArgumentCaptor;
import org.danteplanner.backend.moderation.api.dto.CommentReportRequest;
import org.danteplanner.backend.moderation.api.dto.CommentReportResponse;
import org.danteplanner.backend.moderation.entity.PlannerCommentReport;
import org.danteplanner.backend.moderation.exception.CommentReportAlreadyExistsException;
import org.danteplanner.backend.moderation.repository.PlannerCommentReportRepository;
import org.danteplanner.backend.comment.service.CommentQueryService;
import org.danteplanner.backend.comment.service.CommentModerationTargetAdapter;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.support.IntegrityViolations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.danteplanner.backend.support.Rejections.assertRejected;

/**
 * Unit tests for CommentReportService.
 * Tests report creation and duplicate prevention logic.
 */
@ExtendWith({MockitoExtension.class, ProofScope.class})
class CommentReportServiceTest {

    @Mock
    private PlannerCommentReportRepository reportRepository;

    @Mock
    private PlannerCommentRepository commentRepository;

    private final FakeUsers users = new FakeUsers();

    private CommentReportService service;

    private static final Long COMMENT_INTERNAL_ID = 1L;
    private static final UUID COMMENT_PUBLIC_ID = UUID.randomUUID();
    private static final Long REPORTER_ID = 100L;
    private static final String REASON = "SPAM";
    private static final UUID PLANNER_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new CommentReportService(reportRepository,
                new CommentModerationTargetAdapter(new CommentQueryService(commentRepository, null, null, null, null),
                        null),
                new ReportUniquenessValidator(), new FakeAccountLocks(users),
                new RestrictionCheckService(Clock.systemUTC()));
        users.add(TestDataFactory.unsavedUser(REPORTER_ID));
    }

    @Nested
    class CreateReportTests {

        private CommentRow comment;

        @BeforeEach
        void setUp() {
            comment = CommentRows.live(COMMENT_INTERNAL_ID, COMMENT_PUBLIC_ID, PLANNER_ID, 50L, "content", null, 0);
        }

        @Test
        void createReport_WhenNotReported_CreatesReport() {
            // Arrange
            when(commentRepository.findByPublicId(COMMENT_PUBLIC_ID)).thenReturn(Optional.of(comment));
            when(reportRepository.existsByReporterIdAndCommentId(REPORTER_ID, COMMENT_INTERNAL_ID))
                    .thenReturn(false);
            when(reportRepository.insert(any(UnrestrictedMember.class), eq(COMMENT_INTERNAL_ID), eq(REASON)))
                    .thenAnswer(inv -> {
                        PlannerCommentReport r = new PlannerCommentReport(COMMENT_INTERNAL_ID, REPORTER_ID, REASON);
                        ReflectionTestUtils.setField(r, "createdAt", java.time.Instant.now());
                        return r;
                    });

            CommentReportRequest request = new CommentReportRequest(REASON);

            // Act
            CommentReportResponse response = service.createReport(COMMENT_PUBLIC_ID, REPORTER_ID, request);

            // Assert
            assertThat(response.createdAt()).isNotNull();

            ArgumentCaptor<UnrestrictedMember> reporter = ArgumentCaptor.forClass(UnrestrictedMember.class);
            verify(reportRepository).insert(reporter.capture(), eq(COMMENT_INTERNAL_ID), eq(REASON));
            assertThat(reporter.getValue().userId()).isEqualTo(REPORTER_ID);
        }

        @Test
        void createReport_WhenCommentNotFound_ThrowsException() {
            // Arrange
            when(commentRepository.findByPublicId(COMMENT_PUBLIC_ID)).thenReturn(Optional.empty());
            CommentReportRequest request = new CommentReportRequest(REASON);

            // Act & Assert
            assertRejected(() -> service.createReport(COMMENT_PUBLIC_ID, REPORTER_ID, request))
                    .withCode("COMMENT_NOT_FOUND");

            verify(reportRepository, never()).existsByReporterIdAndCommentId(any(), any());
            verify(reportRepository, never()).insert(any(), any(), any());
        }

        @Test
        void createReport_WhenAlreadyReported_ThrowsException() {
            // Arrange
            when(commentRepository.findByPublicId(COMMENT_PUBLIC_ID)).thenReturn(Optional.of(comment));
            when(reportRepository.existsByReporterIdAndCommentId(REPORTER_ID, COMMENT_INTERNAL_ID))
                    .thenReturn(true);
            CommentReportRequest request = new CommentReportRequest(REASON);

            // Act & Assert
            assertRejected(() -> service.createReport(COMMENT_PUBLIC_ID, REPORTER_ID, request))
                    .withCode("COMMENT_REPORT_ALREADY_EXISTS")
                    .isInstanceOfSatisfying(CommentReportAlreadyExistsException.class, exception -> {
                        assertThat(exception.getCommentId()).isEqualTo(COMMENT_INTERNAL_ID);
                        assertThat(exception.getUserId()).isEqualTo(REPORTER_ID);
                    });
            verify(reportRepository, never()).insert(any(), any(), any());
        }

        @Test
        void createReport_WhenAConcurrentReportWins_SurfacesTheConstraint() {
            DataIntegrityViolationException duplicate =
                    IntegrityViolations.duplicateEntry("planner_comment_reports.uk_comment_report_reporter_comment");
            when(commentRepository.findByPublicId(COMMENT_PUBLIC_ID)).thenReturn(Optional.of(comment));
            when(reportRepository.insert(any(UnrestrictedMember.class), any(), any())).thenThrow(duplicate);

            assertThatThrownBy(() -> service.createReport(
                    COMMENT_PUBLIC_ID, REPORTER_ID, new CommentReportRequest(REASON))).isSameAs(duplicate);
        }

        @Test
        void createReport_WhenCommentDeleted_ThrowsException() {
            // Arrange
            when(commentRepository.findByPublicId(COMMENT_PUBLIC_ID))
                    .thenReturn(Optional.of(CommentRows.deleted(comment, Instant.now())));
            CommentReportRequest request = new CommentReportRequest(REASON);

            // Act & Assert
            assertRejected(() -> service.createReport(COMMENT_PUBLIC_ID, REPORTER_ID, request))
                    .withCode("COMMENT_FORBIDDEN")
                    .satisfies(rejection -> assertThat(rejection.getMessage()).isEqualTo("Cannot report a deleted comment"));

            verify(reportRepository, never()).existsByReporterIdAndCommentId(any(), any());
            verify(reportRepository, never()).insert(any(), any(), any());
        }
    }
}
