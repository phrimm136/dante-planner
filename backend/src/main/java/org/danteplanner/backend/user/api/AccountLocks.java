package org.danteplanner.backend.user.api;

public interface AccountLocks {

    HeldAccount hold(long userId);

    OwnedAccount own(long userId);
}
