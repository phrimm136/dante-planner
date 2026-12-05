package org.danteplanner.backend.moderation.api;

import org.danteplanner.backend.user.api.PurgeableAccount;

public interface PlannerReportPurge {

    void deleteReportsFor(PurgeableAccount purged);
}
