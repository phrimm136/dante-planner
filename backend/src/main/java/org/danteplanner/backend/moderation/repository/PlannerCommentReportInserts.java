package org.danteplanner.backend.moderation.repository;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.entity.PlannerCommentReport;

public interface PlannerCommentReportInserts {

    PlannerCommentReport insert(UnrestrictedMember reporter, Long commentId, String reason);
}
