package org.danteplanner.backend.support;

import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.ActorAndTarget;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.RoleChange;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.Users;

public final class RoleChanges {

    private RoleChanges() {
    }

    public static RoleChange changeRole(AccountLocks locks, Users users, Long actorId, Long targetId,
            UserRole newRole) {
        ActorAndTarget locked = locks.lockActorAndTarget(actorId, targetId);
        return switch (locked.actor()) {
            case HoldOutcome.Held(HeldAccount actor) -> users.changeRole(actor,
                    locked.target().orElseThrow(() -> new UserNotFoundException(targetId)), newRole);
            case HoldOutcome.Inactive inactive -> throw new UserNotFoundException(actorId);
        };
    }
}
