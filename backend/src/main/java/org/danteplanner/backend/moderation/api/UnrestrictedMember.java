package org.danteplanner.backend.moderation.api;

import com.google.errorprone.annotations.CheckReturnValue;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.failure.Result;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.user.api.HeldAccount;

@Parsed
public final class UnrestrictedMember {

    private final HeldAccount held;

    private UnrestrictedMember(HeldAccount held) {
        this.held = held;
    }

    @CheckReturnValue
    public static Result<UnrestrictedMember, Restriction.Imposed> parse(HeldAccount held, Instant now) {
        return switch (Restriction.ofFacts(held.bannedAt(), held.timeoutUntil(), now)) {
            case Restriction.Active active -> Result.ok(new UnrestrictedMember(held));
            case Restriction.Imposed imposed -> Result.err(imposed);
        };
    }

    public long userId() {
        return held.userId();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof UnrestrictedMember member && member.held.equals(held);
    }

    @Override
    public int hashCode() {
        return held.hashCode();
    }

    @Override
    public String toString() {
        return "UnrestrictedMember[" + held + "]";
    }
}
