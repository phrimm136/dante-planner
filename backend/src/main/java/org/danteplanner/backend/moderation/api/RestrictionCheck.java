package org.danteplanner.backend.moderation.api;

import org.danteplanner.backend.shared.restriction.Clearance;
import org.danteplanner.backend.user.api.HeldAccount;

public interface RestrictionCheck {

    UnrestrictedMember clear(HeldAccount held);

    void record(Clearance clearance);
}
