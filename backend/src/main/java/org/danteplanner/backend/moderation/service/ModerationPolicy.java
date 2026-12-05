package org.danteplanner.backend.moderation.service;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.StaffAdmission;
import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.exception.ModerationForbiddenException;
import org.danteplanner.backend.shared.exception.DomainException;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserBannedException;
import org.danteplanner.backend.user.api.UserTimedOutException;
import org.danteplanner.backend.user.api.UserRole;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.time.Clock;
import java.util.Map;
import java.util.function.Supplier;

@Service
public class ModerationPolicy implements StaffAdmission {

    private record Authority(UserRole minimumActorRole, String power, String verb) {}

    private static final Map<ModerationActionType, Authority> AUTHORITIES = Map.of(
            ModerationActionType.TIMEOUT,
            new Authority(UserRole.MODERATOR, "timeout users", "timeout"),
            ModerationActionType.CLEAR_TIMEOUT,
            new Authority(UserRole.MODERATOR, "clear timeouts", "clear the timeout of"),
            ModerationActionType.BAN,
            new Authority(UserRole.ADMIN, "ban users", "ban"),
            ModerationActionType.UNBAN,
            new Authority(UserRole.ADMIN, "unban users", "unban"),
            ModerationActionType.DELETE_COMMENT,
            new Authority(UserRole.MODERATOR, "delete comments", "delete a comment of"),
            ModerationActionType.DELETE_PLANNER,
            new Authority(UserRole.MODERATOR, "take down planners", "take down a planner of"),
            ModerationActionType.UNPUBLISH_PLANNER,
            new Authority(UserRole.MODERATOR, "unpublish planners", "unpublish a planner of"),
            ModerationActionType.HIDE_FROM_RECOMMENDED,
            new Authority(UserRole.MODERATOR, "hide planners from recommended", "hide a planner of"),
            ModerationActionType.UNHIDE_FROM_RECOMMENDED,
            new Authority(UserRole.MODERATOR, "unhide planners from recommended", "unhide a planner of"));

    private static final Map<UserRole, String> ROLE_PLURAL = Map.of(
            UserRole.NORMAL, "users",
            UserRole.MODERATOR, "moderators",
            UserRole.ADMIN, "administrators");

    private final AccountLocks accountLocks;
    private final Clock clock;

    public ModerationPolicy(AccountLocks accountLocks, Clock clock) {
        this.accountLocks = accountLocks;
        this.clock = clock;
    }

    public StaffMember requireActor(long actorId, ModerationActionType action) {
        return requireActor(accountLocks.holdIfActive(actorId), action);
    }

    public StaffMember requireActor(HoldOutcome actor, ModerationActionType action) {
        Authority authority = authorityOf(action);
        return admitted(actor, authority.minimumActorRole(), () -> rankTooLow(authority));
    }

    @Override
    public StaffMember admit(HoldOutcome actor, UserRole minimum) {
        return admitted(actor, minimum, () -> routeRankTooLow(minimum));
    }

    private StaffMember admitted(HoldOutcome actor, UserRole minimum,
            Supplier<ModerationForbiddenException> forbidden) {
        return switch (actor) {
            case HoldOutcome.Held(HeldAccount held) -> StaffMember.parse(held, minimum, clock.instant())
                    .orElseThrow(refusal -> refused(held.userId(), refusal, forbidden));
            case HoldOutcome.Inactive inactive -> throw forbidden.get();
        };
    }

    private static DomainException refused(long actorId, StaffMember.Refusal refusal,
            Supplier<ModerationForbiddenException> forbidden) {
        return switch (refusal) {
            case StaffMember.Restricted(Restriction.Banned banned) -> new UserBannedException(actorId, banned.at());
            case StaffMember.Restricted(Restriction.TimedOut timedOut) ->
                    new UserTimedOutException(actorId, timedOut.until());
            case StaffMember.RankBelow rankBelow -> forbidden.get();
        };
    }

    public OwnedAccount requireCanRestrict(StaffMember actor, OwnedAccount target, ModerationActionType action) {
        if (!actor.role().outranks(target.role())) {
            throw targetNotOutranked(authorityOf(action));
        }
        return target;
    }

    private static Authority authorityOf(ModerationActionType action) {
        Authority authority = AUTHORITIES.get(action);
        Assert.notNull(authority, () -> "Not a moderator action: " + action);
        return authority;
    }

    private static ModerationForbiddenException rankTooLow(Authority authority) {
        return new ModerationForbiddenException("Only %s can %s"
                .formatted(ROLE_PLURAL.get(authority.minimumActorRole()), authority.power()));
    }

    private static ModerationForbiddenException routeRankTooLow(UserRole minimum) {
        return new ModerationForbiddenException("Only %s can access this route".formatted(ROLE_PLURAL.get(minimum)));
    }

    private static ModerationForbiddenException targetNotOutranked(Authority authority) {
        return new ModerationForbiddenException(
                "Cannot %s a user of equal or higher rank".formatted(authority.verb()));
    }
}
