package org.danteplanner.backend.moderation.repository;

import java.util.UUID;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.entity.PlannerReport;

public interface PlannerReportInserts {

    PlannerReport insert(UnrestrictedMember reporter, UUID plannerId);
}
