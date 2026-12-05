package org.danteplanner.backend.support;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.service.RestrictionCheckService;
import org.danteplanner.backend.shared.restriction.Clearance;
import org.danteplanner.backend.shared.restriction.PrivateWrite;
import org.danteplanner.backend.user.api.HeldAccount;

public class RecordingRestrictionCheck implements RestrictionCheck {

    public enum Decision {
        CHECKED,
        PRIVATE
    }

    private final RestrictionCheck check = new RestrictionCheckService(Clock.systemUTC());
    private final List<Decision> decisions = new ArrayList<>();
    private final List<Clearance> clearances = new ArrayList<>();

    public List<Decision> decisions() {
        return List.copyOf(decisions);
    }

    public List<Clearance> clearances() {
        return List.copyOf(clearances);
    }

    @Override
    public UnrestrictedMember clear(HeldAccount held) {
        decisions.add(Decision.CHECKED);
        UnrestrictedMember member = check.clear(held);
        clearances.add(new Clearance.Member(member.userId()));
        return member;
    }

    @Override
    public void record(Clearance clearance) {
        switch (clearance) {
            case PrivateWrite privateWrite -> decisions.add(Decision.PRIVATE);
            case Clearance.Member member -> { }
        }
        clearances.add(clearance);
        check.record(clearance);
    }
}
