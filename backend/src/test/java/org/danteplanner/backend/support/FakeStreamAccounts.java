package org.danteplanner.backend.support;

import org.danteplanner.backend.shared.sse.StreamAccountProvider;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.api.UserSummary;

public class FakeStreamAccounts implements StreamAccountProvider {

    private final FakeUsers users;

    public FakeStreamAccounts(FakeUsers users) {
        this.users = users;
    }

    @Override
    public String accountOf(Long userId) {
        return users.findActiveById(userId)
                .map(UserSummary::usernameSuffix)
                .orElseThrow(() -> new UserNotFoundException(userId));
    }
}
