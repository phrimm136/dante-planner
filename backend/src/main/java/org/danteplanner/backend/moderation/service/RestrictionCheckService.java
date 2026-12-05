package org.danteplanner.backend.moderation.service;

import java.time.Clock;

import org.springframework.stereotype.Service;

import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.shared.restriction.Clearance;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.shared.restriction.RestrictionTransactionHook;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.UserBannedException;
import org.danteplanner.backend.user.api.UserTimedOutException;

/**
 * Refuses a banned or timed-out user's write, judging the restriction read under the account's shared lock.
 */
@Service
public class RestrictionCheckService implements RestrictionCheck {

    private final Clock clock;

    public RestrictionCheckService(Clock clock) {
        this.clock = clock;
    }

    @Override
    public UnrestrictedMember clear(HeldAccount held) {
        UnrestrictedMember member = UnrestrictedMember.parse(held, clock.instant())
                .orElseThrow(imposed -> switch (imposed) {
                    case Restriction.Banned banned -> new UserBannedException(held.userId(), banned.at());
                    case Restriction.TimedOut timedOut -> new UserTimedOutException(held.userId(), timedOut.until());
                });
        RestrictionTransactionHook.record(new Clearance.Member(member.userId()));
        return member;
    }

    @Override
    public void record(Clearance clearance) {
        RestrictionTransactionHook.record(clearance);
    }
}
