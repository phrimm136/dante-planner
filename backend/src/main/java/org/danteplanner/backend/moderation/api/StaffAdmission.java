package org.danteplanner.backend.moderation.api;

import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.UserRole;

public interface StaffAdmission {

    StaffMember admit(HoldOutcome actor, UserRole minimum);
}
