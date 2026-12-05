package org.danteplanner.backend.user.api;

import java.time.Instant;

public interface AccountLocks {

    HeldAccount hold(long userId);

    OwnedAccount own(long userId);

    HeldAccount holdNamed(long userId);

    HoldOutcome holdIfActive(long userId);

    OwnedAccount ownNamed(long userId);

    AnyLifeOutcome ownAnyLife(long userId);

    PurgeableOutcome ownPurgeable(long userId, Instant cutoff);

    default ActorAndTarget lockActorAndTarget(long actorId, long targetId) {
        if (actorId == targetId) {
            OwnedAccount self = ownNamed(targetId);
            return new ActorAndTarget(new HoldOutcome.Held(self.asHeld()), self);
        }
        if (actorId < targetId) {
            HoldOutcome actor = holdIfActive(actorId);
            return new ActorAndTarget(actor, ownNamed(targetId));
        }
        OwnedAccount target = ownNamed(targetId);
        return new ActorAndTarget(holdIfActive(actorId), target);
    }
}
