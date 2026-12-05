package org.danteplanner.backend.moderation.api;

import com.google.errorprone.annotations.CheckReturnValue;

import java.time.Instant;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.failure.Result;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.UserRole;

@Parsed
public final class StaffMember {

    private final HeldAccount held;

    private StaffMember(HeldAccount held) {
        this.held = held;
    }

    public sealed interface Refusal {
    }

    public record Restricted(Restriction.Imposed restriction) implements Refusal {
    }

    public record RankBelow(UserRole role, UserRole minimum) implements Refusal {
    }

    @CheckReturnValue
    public static Result<StaffMember, Refusal> parse(HeldAccount held, UserRole minimum, Instant now) {
        return switch (Restriction.ofFacts(held.bannedAt(), held.timeoutUntil(), now)) {
            case Restriction.Imposed imposed -> Result.err(new Restricted(imposed));
            case Restriction.Active active -> held.role().hasRankAtLeast(minimum)
                    ? Result.ok(new StaffMember(held))
                    : Result.err(new RankBelow(held.role(), minimum));
        };
    }

    public long userId() {
        return held.userId();
    }

    public UserRole role() {
        return held.role();
    }

    public HeldAccount held() {
        return held;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StaffMember staff && staff.held.equals(held);
    }

    @Override
    public int hashCode() {
        return held.hashCode();
    }

    @Override
    public String toString() {
        return "StaffMember[" + held + "]";
    }
}
