package org.danteplanner.backend.comment.repository;

import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;

public interface PlannerCommentInserts {

    PlannerComment insert(UnrestrictedMember author, PlannerComment comment);
}
