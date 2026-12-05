package org.danteplanner.backend.user.api;

public interface AccountLifecycleParticipant {

    default void accountDeactivated(OwnedAccount account) {
    }

    default void accountReactivated(DeactivatedAccount account) {
    }

    default void reassignToSentinel(PurgeableAccount account, Long sentinelUserId) {
    }

    default void deleteOwnedData(PurgeableAccount account) {
    }
}
