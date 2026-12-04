package org.danteplanner.backend.user.repository;

import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;

public interface UserLocks {

    HeldAccount hold(long userId);

    OwnedAccount own(long userId);
}
