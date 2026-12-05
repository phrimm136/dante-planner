package org.danteplanner.backend.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.HoldOutcome;
import org.danteplanner.backend.user.api.OwnOutcome;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableOutcome;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.api.UserSummary;
import org.danteplanner.backend.user.entity.AccountLife;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.exception.AccountDeletedException;
import org.danteplanner.backend.user.service.UsersApiAdapter;

public class FakeAccountLocks implements AccountLocks {

    private final FakeUsers users;
    private final List<String> taken = new ArrayList<>();

    public FakeAccountLocks(FakeUsers users) {
        this.users = users;
    }

    @Override
    public HeldAccount hold(long userId) {
        UserSummary user = active(userId, new AccountDeletedException(userId));
        taken.add("hold " + userId);
        return Proofs.heldAccount(user);
    }

    @Override
    public OwnedAccount own(long userId) {
        UserSummary user = active(userId, new AccountDeletedException(userId));
        taken.add("own " + userId);
        return Proofs.ownedAccount(user);
    }

    @Override
    public HeldAccount holdNamed(long userId) {
        UserSummary user = active(userId, new UserNotFoundException(userId));
        taken.add("hold " + userId);
        return Proofs.heldAccount(user);
    }

    @Override
    public HoldOutcome holdIfActive(long userId) {
        taken.add("hold " + userId);
        return users.findActiveById(userId).<HoldOutcome>fold(
                user -> new HoldOutcome.Held(Proofs.heldAccount(user)), HoldOutcome.Inactive::new);
    }

    @Override
    public OwnedAccount ownNamed(long userId) {
        UserSummary user = active(userId, new UserNotFoundException(userId));
        taken.add("own " + userId);
        return Proofs.ownedAccount(user);
    }

    @Override
    public OwnOutcome ownIfActive(long userId) {
        taken.add("own " + userId);
        return users.findActiveById(userId).<OwnOutcome>fold(
                user -> new OwnOutcome.Owned(Proofs.ownedAccount(user)), OwnOutcome.Inactive::new);
    }

    @Override
    public AnyLifeOutcome ownAnyLife(long userId) {
        User user = users.rowOf(userId).orElseThrow(() -> new UserNotFoundException(userId));
        taken.add("own any life " + userId);
        return switch (user.life()) {
            case AccountLife.Live live -> new AnyLifeOutcome.Live(Proofs.ownedAccount(UsersApiAdapter.toSummary(user)));
            case AccountLife.Deactivated deactivated ->
                    new AnyLifeOutcome.Deactivated(Proofs.deactivatedAccount(userId, deactivated.purgeAt()));
        };
    }

    @Override
    public PurgeableOutcome ownPurgeable(long userId, Instant cutoff) {
        taken.add("own purgeable " + userId);
        boolean purgeable = users.rowOf(userId)
                .filter(user -> user.life() instanceof AccountLife.Deactivated deactivated
                        && deactivated.purgeAt().isBefore(cutoff))
                .fold(user -> true, () -> false);
        return purgeable
                ? new PurgeableOutcome.Purgeable(Proofs.purgeableAccount(userId))
                : new PurgeableOutcome.NotPurgeable();
    }

    public List<String> taken() {
        return List.copyOf(taken);
    }

    private UserSummary active(long userId, RuntimeException absent) {
        return users.findActiveById(userId).orElseThrow(() -> absent);
    }
}
