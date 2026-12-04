package org.danteplanner.backend.support;

import java.util.ArrayList;
import java.util.List;

import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserSummary;
import org.danteplanner.backend.user.exception.AccountDeletedException;

public class FakeAccountLocks implements AccountLocks {

    private final FakeUsers users;
    private final List<String> taken = new ArrayList<>();

    public FakeAccountLocks(FakeUsers users) {
        this.users = users;
    }

    @Override
    public HeldAccount hold(long userId) {
        UserSummary user = active(userId);
        taken.add("hold " + userId);
        return HeldAccount.of(user.id(), user.role(), user.bannedAt(), user.timeoutUntil());
    }

    @Override
    public OwnedAccount own(long userId) {
        UserSummary user = active(userId);
        taken.add("own " + userId);
        return OwnedAccount.of(user.id(), user.role(), user.bannedAt(), user.timeoutUntil());
    }

    public List<String> taken() {
        return List.copyOf(taken);
    }

    private UserSummary active(long userId) {
        return users.findActiveById(userId).orElseThrow(() -> new AccountDeletedException(userId));
    }
}
