package org.danteplanner.backend.user.validation;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.LastAdministratorException;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.RoleShift;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.exception.RoleUnchangedException;
import org.danteplanner.backend.user.exception.UserForbiddenException;
import org.danteplanner.backend.user.repository.UserRepository;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RoleChangeValidator {

    private final UserRepository userRepository;

    @Parsed
    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class AllowedRoleChange {

        private final UserRole newRole;

        private static AllowedRoleChange of(RankDecision.Allowed allowed) {
            return new AllowedRoleChange(allowed.newRole());
        }

        private static AllowedRoleChange of(RankDecision.DemotesAdministrator demotion, long activeAdministrators) {
            refuseLastAdministrator(activeAdministrators);
            return new AllowedRoleChange(demotion.newRole());
        }
    }

    @Parsed
    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class DeletableAccount {

        private final Long userId;

        private static DeletableAccount of(OwnedAccount account) {
            return new DeletableAccount(account.userId());
        }

        private static DeletableAccount ofAdministrator(OwnedAccount account, long activeAdministrators) {
            refuseLastAdministrator(activeAdministrators);
            return new DeletableAccount(account.userId());
        }
    }

    private enum RankRefusal {
        GRANT_ABOVE_OWN("Cannot grant role higher than your own"),
        TARGET_NOT_BELOW("Cannot modify user of equal or higher rank");

        private final String message;

        RankRefusal(String message) {
            this.message = message;
        }
    }

    private sealed interface RankDecision {

        record Refused(RankRefusal refusal) implements RankDecision {
        }

        record Unchanged(UserRole role) implements RankDecision {
        }

        record Allowed(UserRole newRole) implements RankDecision {
        }

        record DemotesAdministrator(UserRole newRole) implements RankDecision {
        }

        static RankDecision of(Parties parties, UserRole newRole) {
            if (newRole.outranks(parties.actorRole())) {
                return new Refused(RankRefusal.GRANT_ABOVE_OWN);
            }
            boolean self = parties.actorId() == parties.targetId();
            if (!self && parties.targetRole().hasRankAtLeast(parties.actorRole())) {
                return new Refused(RankRefusal.TARGET_NOT_BELOW);
            }
            return switch (RoleShift.of(parties.targetRole(), newRole)) {
                case SAME -> new Unchanged(newRole);
                case PROMOTED -> new Allowed(newRole);
                case DEMOTED -> parties.targetRole() == UserRole.ADMIN
                        ? new DemotesAdministrator(newRole)
                        : new Allowed(newRole);
            };
        }
    }

    private record Parties(long actorId, UserRole actorRole, long targetId, UserRole targetRole) {
    }

    public AllowedRoleChange requireCanChangeRole(HeldAccount actor, OwnedAccount target, UserRole newRole) {
        Parties parties = new Parties(actor.userId(), actor.role(), target.userId(), target.role());
        return switch (RankDecision.of(parties, newRole)) {
            case RankDecision.Refused refused -> throw new UserForbiddenException(refused.refusal().message);
            case RankDecision.Unchanged unchanged -> throw new RoleUnchangedException(unchanged.role());
            case RankDecision.Allowed allowed -> AllowedRoleChange.of(allowed);
            case RankDecision.DemotesAdministrator demotion ->
                    AllowedRoleChange.of(demotion, activeAdministrators());
        };
    }

    public DeletableAccount requireDeletable(OwnedAccount account) {
        return account.role() == UserRole.ADMIN
                ? DeletableAccount.ofAdministrator(account, activeAdministrators())
                : DeletableAccount.of(account);
    }

    private long activeAdministrators() {
        return userRepository.countByRoleAndDeletedAtIsNull(UserRole.ADMIN);
    }

    private static void refuseLastAdministrator(long activeAdministrators) {
        if (activeAdministrators <= 1) {
            throw new LastAdministratorException();
        }
    }
}
