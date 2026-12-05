package org.danteplanner.backend.support;

import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

import static org.mockito.ArgumentMatchers.argThat;

public final class AccountMatchers {

    private AccountMatchers() {
    }

    public static OwnedAccount owned(long userId) {
        return argThat(account -> account != null && account.userId() == userId);
    }

    public static DeactivatedAccount deactivated(long userId) {
        return argThat(account -> account != null && account.userId() == userId);
    }

    public static PurgeableAccount purgeable(long userId) {
        return argThat(account -> account != null && account.userId() == userId);
    }
}
