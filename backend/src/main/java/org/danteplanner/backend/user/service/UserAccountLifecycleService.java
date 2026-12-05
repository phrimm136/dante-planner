package org.danteplanner.backend.user.service;

import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.failure.CommandOutcome;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.user.api.AccountLifecycleParticipant;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.danteplanner.backend.user.api.PurgeableOutcome;
import org.danteplanner.backend.user.api.SessionEndHandler;
import org.danteplanner.backend.user.api.Users;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.validation.RoleChangeValidator;
import org.danteplanner.backend.user.validation.RoleChangeValidator.DeletableAccount;
import org.danteplanner.backend.user.validation.WrittenAccount;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Service responsible for user account lifecycle operations.
 */
@Service
@Slf4j
public class UserAccountLifecycleService {

    public static final Long SENTINEL_USER_ID = Users.SENTINEL_USER_ID;

    private final UserRepository userRepository;
    private final AccountLocks accountLocks;
    private final List<AccountLifecycleParticipant> participants;
    private final SessionEndHandler sessionEndHandler;
    private final RoleChangeValidator roleChangeValidator;
    private final Clock clock;
    private final int gracePeriodDays;

    public UserAccountLifecycleService(
            UserRepository userRepository,
            AccountLocks accountLocks,
            List<AccountLifecycleParticipant> participants,
            SessionEndHandler sessionEndHandler,
            RoleChangeValidator roleChangeValidator,
            Clock clock,
            @Value("${app.user.deletion.grace-period-days:30}") int gracePeriodDays) {
        this.userRepository = userRepository;
        this.accountLocks = accountLocks;
        this.participants = List.copyOf(participants);
        this.sessionEndHandler = sessionEndHandler;
        this.roleChangeValidator = roleChangeValidator;
        this.clock = clock;
        this.gracePeriodDays = gracePeriodDays;
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public Instant deleteAccount(Long userId) {
        OwnedAccount owned;
        switch (accountLocks.ownAnyLife(userId)) {
            case AnyLifeOutcome.Deactivated(DeactivatedAccount deactivated) -> {
                return deactivated.purgeAt();
            }
            case AnyLifeOutcome.Live(OwnedAccount live) -> owned = live;
        }

        DeletableAccount deletable = roleChangeValidator.requireDeletable(owned);

        Instant now = clock.instant();
        Instant scheduledDeleteAt = now.plus(Duration.ofDays(gracePeriodDays));
        WrittenAccount written = WrittenAccount.of(deletable.getUserId(),
                WriteOutcome.of(userRepository.softDelete(owned, now, scheduledDeleteAt)));
        FreshnessDeclarations.declare(new FreshnessScope.User(written.userId()));

        participants.forEach(participant -> participant.accountDeactivated(owned));
        sessionEndHandler.endAllSessions(userId);
        log.info("User {} requested account deletion", userId);

        return scheduledDeleteAt;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void reactivateAccount(Long userId) {
        switch (accountLocks.ownAnyLife(userId)) {
            case AnyLifeOutcome.Live live -> { }
            case AnyLifeOutcome.Deactivated(DeactivatedAccount deactivated) -> {
                WrittenAccount written = WrittenAccount.of(userId,
                        WriteOutcome.of(userRepository.reactivate(deactivated, clock.instant())));
                FreshnessDeclarations.declare(new FreshnessScope.User(written.userId()));
                participants.forEach(participant -> participant.accountReactivated(deactivated));
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PurgeOutcome performHardDelete(Long userId, Instant cutoff) {
        return switch (accountLocks.ownPurgeable(userId, cutoff)) {
            case PurgeableOutcome.NotPurgeable notPurgeable -> PurgeOutcome.NO_LONGER_ELIGIBLE;
            case PurgeableOutcome.Purgeable(PurgeableAccount purgeable) -> {
                try {
                    sessionEndHandler.endAllSessions(userId);
                } catch (DataAccessException e) {
                    log.warn("Token invalidation unavailable for purged user {}; tokens lapse at expiry",
                            userId, e);
                }

                participants.forEach(participant -> participant.reassignToSentinel(purgeable, SENTINEL_USER_ID));
                participants.forEach(participant -> participant.deleteOwnedData(purgeable));

                // The user row's CASCADE removes the planner cores and their FK-bearing children.
                userRepository.purge(purgeable);
                yield PurgeOutcome.PURGED;
            }
        };
    }

    /** What a hard-delete attempt did to the account it was given. */
    public enum PurgeOutcome implements CommandOutcome {
        PURGED,
        NO_LONGER_ELIGIBLE
    }
}
