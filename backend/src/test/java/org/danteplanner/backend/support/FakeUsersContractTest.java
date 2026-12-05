package org.danteplanner.backend.support;

import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AuthProviderType;
import org.danteplanner.backend.user.api.Users;
import org.danteplanner.backend.user.entity.User;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FakeUsersContractTest implements UsersContract, UsersRoleChangeContract {

    private final FakeUsers users = new FakeUsers();

    private final FakeAccountLocks accountLocks = new FakeAccountLocks(users);

    @Override
    public Users users() {
        return users;
    }

    @Override
    public AccountLocks accountLocks() {
        return accountLocks;
    }

    @Override
    public User persisted(User user) {
        return users.add(user);
    }

    @Override
    public Long liveSentinelId() {
        return users.add(User.builder()
                .id(Users.SENTINEL_USER_ID)
                .email("[deleted]")
                .provider(AuthProviderType.SYSTEM)
                .providerId("DELETED_USER_SENTINEL")
                .build()).getId();
    }

    @Override
    public Class<? extends RuntimeException> duplicateKeyFailure() {
        return IllegalStateException.class;
    }

    @Override
    public void leaveNoAdministrator() {
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return ProofScope.around(work);
    }

    @Test
    void add_WhenTheIdIsTaken_IsRejectedByThePrimaryKey() {
        User user = users.add(UsersContract.newUser().build());

        assertThatThrownBy(() -> users.add(UsersContract.newUser().id(user.getId()).build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate users.PRIMARY id " + user.getId());
    }

    @Test
    void add_WhenThePublicIdIsTaken_IsRejectedByThePublicIdKey() {
        UUID publicId = UUID.randomUUID();
        users.add(UsersContract.newUser().publicId(publicId).build());

        assertThatThrownBy(() -> users.add(UsersContract.newUser().publicId(publicId).build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Duplicate users.idx_user_public_id " + publicId);
    }
}
