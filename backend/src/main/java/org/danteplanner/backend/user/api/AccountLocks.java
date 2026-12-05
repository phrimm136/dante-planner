package org.danteplanner.backend.user.api;

import java.time.Instant;

public interface AccountLocks {

    HeldAccount hold(long userId);

    OwnedAccount own(long userId);

    HeldAccount holdNamed(long userId);

    HoldOutcome holdIfActive(long userId);

    OwnedAccount ownNamed(long userId);

    OwnOutcome ownIfActive(long userId);

    AnyLifeOutcome ownAnyLife(long userId);

    PurgeableOutcome ownPurgeable(long userId, Instant cutoff);

    default ActorAndTarget lockActorAndTarget(long actorId, long targetId) {
        if (actorId == targetId) {
            return switch (ownIfActive(targetId)) {
                case OwnOutcome.Owned owned -> new ActorAndTarget(new HoldOutcome.Held(owned.account().asHeld()), owned);
                case OwnOutcome.Inactive inactive -> new ActorAndTarget(new HoldOutcome.Inactive(), inactive);
            };
        }
        if (actorId < targetId) {
            HoldOutcome actor = holdIfActive(actorId);
            return new ActorAndTarget(actor, ownIfActive(targetId));
        }
        OwnOutcome target = ownIfActive(targetId);
        return new ActorAndTarget(holdIfActive(actorId), target);
    }
}
