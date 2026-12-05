package org.danteplanner.backend.comment.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.comment.dto.CommentVoteResponse;
import org.danteplanner.backend.comment.dto.CommentNotificationsResponse;
import org.danteplanner.backend.comment.entity.CommentVoteType;
import org.danteplanner.backend.comment.repository.PlannerCommentContentRepository;
import org.danteplanner.backend.comment.repository.PlannerCommentStatsRepository;
import org.danteplanner.backend.comment.repository.PlannerCommentVoteRepository;
import org.danteplanner.backend.comment.validation.CommentAuthorshipValidator.AuthoredComment;
import org.danteplanner.backend.comment.validation.CommentRefusal;
import org.danteplanner.backend.comment.validation.CommentStateValidator;
import org.danteplanner.backend.comment.validation.CommentStateValidator.LiveComment;
import org.danteplanner.backend.moderation.api.dto.CommentReportRequest;
import org.danteplanner.backend.moderation.api.dto.CommentReportResponse;
import org.danteplanner.backend.moderation.api.CommentReports;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.user.api.AccountLocks;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;

/**
 * Social actions a reader takes on a comment: the immutable upvote, the report, and the author's
 * own notification preference for the thread beneath it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CommentEngagementService {

    private final PlannerCommentContentRepository contentRepository;
    private final PlannerCommentStatsRepository statsRepository;
    private final PlannerCommentVoteRepository commentVoteRepository;
    private final CommentQueryService commentQueryService;
    private final CommentReports reportService;
    private final AccountLocks accountLocks;
    private final RestrictionCheck restrictionCheck;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CommentVoteResponse castUpvote(UUID commentPublicId, Long userId) {
        UnrestrictedMember voter = restrictionCheck.clear(accountLocks.hold(userId));
        LiveComment live = LiveComment
                .of(commentQueryService.requireByPublicId(commentPublicId), CommentRefusal.VOTE_DELETED)
                .orElseThrow(CommentRefusal::toException);
        Long commentId = live.comment().id();
        UUID plannerId = live.comment().plannerId();

        switch (WriteOutcome.of(commentVoteRepository.insertIgnore(voter, commentId, CommentVoteType.UP.name()))) {
            case APPLIED -> {
                statsRepository.incrementUpvoteCount(voter, commentId);
                FreshnessDeclarations.declare(new FreshnessScope.Planner(plannerId));
            }
            case NOTHING -> throw CommentStateValidator.alreadyVoted(commentPublicId, userId);
        }

        CommentVoteResponse response = new CommentVoteResponse(
                commentPublicId, statsRepository.upvoteCountOf(commentId), true);

        log.debug("User {} cast immutable upvote on comment {}", userId, commentPublicId);

        return response;
    }

    @Transactional
    public CommentNotificationsResponse setNotifications(UUID commentPublicId, Long userId,
            NotificationSetting setting) {
        AuthoredComment authored = AuthoredComment
                .of(commentQueryService.requireByPublicId(commentPublicId), userId, CommentRefusal.NOTIFICATIONS_NOT_AUTHOR)
                .orElseThrow(CommentRefusal::toException);

        switch (WriteOutcome.of(contentRepository.setAuthorNotifications(authored.comment().id(), setting))) {
            case APPLIED ->
                    FreshnessDeclarations.declare(new FreshnessScope.Planner(authored.comment().plannerId()));
            case NOTHING -> throw CommentStateValidator.gone(commentPublicId);
        }

        log.info("User {} set notifications {} for comment {}", userId,
                setting.name().toLowerCase(Locale.ROOT), commentPublicId);

        return CommentNotificationsResponse.of(setting);
    }

    public CommentReportResponse reportComment(UUID commentPublicId, Long userId, CommentReportRequest request) {
        return reportService.createReport(commentPublicId, userId, request);
    }
}
