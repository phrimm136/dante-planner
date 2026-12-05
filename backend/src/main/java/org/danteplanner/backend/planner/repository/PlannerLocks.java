package org.danteplanner.backend.planner.repository;

import java.util.UUID;

import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

public interface PlannerLocks {

    PlannerLockOutcome lock(UUID plannerId);

    PlannerLockOutcome lockClaimed(OwnedAccount owner, UUID plannerId);

    LockedPlanners<OwnedAccount> lockAllOwnedBy(OwnedAccount owner);

    LockedPlanners<DeactivatedAccount> lockAllOwnedBy(DeactivatedAccount owner);

    LockedPlanners<PurgeableAccount> lockAllOwnedBy(PurgeableAccount owner);
}
