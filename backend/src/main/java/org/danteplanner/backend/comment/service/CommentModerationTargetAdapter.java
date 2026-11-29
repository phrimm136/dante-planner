package org.danteplanner.backend.comment.service;

import lombok.RequiredArgsConstructor;
import org.danteplanner.backend.comment.repository.CommentRow;
import org.danteplanner.backend.comment.validation.CommentRefusal;
import org.danteplanner.backend.comment.validation.CommentStateValidator.LiveComment;
import org.danteplanner.backend.moderation.api.CommentModerationTarget;
import org.danteplanner.backend.moderation.api.ModeratedComment;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CommentModerationTargetAdapter implements CommentModerationTarget {

    private final CommentQueryService commentQueryService;
    private final CommentCommandService commentCommandService;

    @Override
    public ModeratedComment requireByPublicId(UUID commentPublicId) {
        return moderated(commentQueryService.requireByPublicId(commentPublicId));
    }

    @Override
    public WriteOutcome softDelete(Long commentId) {
        return commentCommandService.softDelete(commentQueryService.requireById(commentId));
    }

    @Override
    public Long requireReportable(UUID commentPublicId) {
        LiveComment live = LiveComment
                .of(commentQueryService.requireByPublicId(commentPublicId), CommentRefusal.REPORT_DELETED)
                .orElseThrow(CommentRefusal::toException);
        return live.comment().id();
    }

    private static ModeratedComment moderated(CommentRow comment) {
        return new ModeratedComment(comment.id(), comment.publicId());
    }
}
