package org.danteplanner.backend.support;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.UserSummary;

public final class Proofs {

    private Proofs() {
    }

    public static HeldAccount heldAccount(UserSummary user) {
        return underLock(new LockRequest.Account(user.id(), Mode.SHARED),
                witness -> HeldAccount.of(witness, user.id(), user.role(), user.bannedAt(), user.timeoutUntil()));
    }

    public static OwnedAccount ownedAccount(UserSummary user) {
        return underLock(new LockRequest.Account(user.id(), Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, user.id(), user.role(), user.bannedAt(), user.timeoutUntil()));
    }

    public static OwnedAccount ownedAccount(long userId, UserRole role) {
        return underLock(new LockRequest.Account(userId, Mode.EXCLUSIVE),
                witness -> OwnedAccount.of(witness, userId, role, null, null));
    }

    public static DeactivatedAccount deactivatedAccount(long userId, Instant purgeAt) {
        return underLock(new LockRequest.Account(userId, Mode.EXCLUSIVE),
                witness -> DeactivatedAccount.of(witness, userId, purgeAt));
    }

    public static PurgeableAccount purgeableAccount(long userId) {
        return underLock(new LockRequest.Account(userId, Mode.EXCLUSIVE),
                witness -> PurgeableAccount.of(witness, userId));
    }

    public static UnrestrictedMember unrestrictedMember(UserSummary user, Instant now) {
        return UnrestrictedMember.parse(heldAccount(user), now)
                .orElseThrow(imposed -> new IllegalStateException(user.id() + " is restricted: " + imposed));
    }

    public static StaffMember staffMember(UserSummary user) {
        return StaffMember.parse(heldAccount(user), user.role(), Instant.now())
                .orElseThrow(refusal -> new IllegalStateException(user.id() + " is not staff: " + refusal));
    }

    public static LockedPlanner lockedPlanner(UUID plannerId) {
        return underLock(new LockRequest.Planner(plannerId), witness -> LockedPlanner.of(witness, plannerId));
    }

    public static <L> LockedPlanners<L> lockedPlanners(long ownerId, List<UUID> ids) {
        return underLock(new LockRequest.PlannersOf(ownerId), witness -> LockedPlanners.of(witness, ownerId, ids));
    }

    public static <P> P underLock(LockRequest request, Function<Witness, P> statement) {
        return LockOrder.acquire(request, statement);
    }
}
