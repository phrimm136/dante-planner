package org.danteplanner.backend.moderation.api;

import java.util.UUID;

import org.danteplanner.backend.shared.failure.WriteOutcome;

public interface CommentModerationTarget {

    ModeratedComment requireByPublicId(UUID commentPublicId);

    WriteOutcome softDelete(Long commentId);

    Long requireReportable(UUID commentPublicId);
}
