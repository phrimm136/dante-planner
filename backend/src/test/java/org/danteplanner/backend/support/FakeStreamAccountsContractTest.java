package org.danteplanner.backend.support;

import org.danteplanner.backend.shared.sse.StreamAccountProvider;
import org.danteplanner.backend.user.entity.User;

class FakeStreamAccountsContractTest implements StreamAccountsContract {

    private final FakeUsers users = new FakeUsers();
    private final FakeStreamAccounts accounts = new FakeStreamAccounts(users);

    @Override
    public StreamAccountProvider accounts() {
        return accounts;
    }

    @Override
    public User persisted(User user) {
        return users.add(user);
    }
}
