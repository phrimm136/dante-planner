package org.danteplanner.backend.user.service;

import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.failure.CommandOutcome;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.user.api.AccountLifecycleParticipant;
import org.danteplanner.backend.user.api.SessionEndHandler;
import org.danteplanner.backend.user.entity.AccountLife;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserNotFoundException;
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
    private final List<AccountLifecycleParticipant> participants;
    private final SessionEndHandler sessionEndHandler;
    private final RoleChangeValidator roleChangeValidator;
    private final Clock clock;
    private final int gracePeriodDays;

    public UserAccountLifecycleService(
            UserRepository userRepository,
            List<AccountLifecycleParticipant> participants,
            SessionEndHandler sessionEndHandler,
            RoleChangeValidator roleChangeValidator,
            Clock clock,
            @Value("${app.user.deletion.grace-period-days:30}") int gracePeriodDays) {
        this.userRepository = userRepository;
        this.participants = List.copyOf(participants);
        this.sessionEndHandler = sessionEndHandler;
        this.roleChangeValidator = roleChangeValidator;
        this.clock = clock;
        this.gracePeriodDays = gracePeriodDays;
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public Instant deleteAccount(Long userId) {
        User user = userRepository.findWithLockById(userId)
                .orElseThrow(() -> new UserNotFoundException(userId));

        switch (user.life()) {
            case AccountLife.Deactivated deactivated -> {
                return deactivated.purgeAt();
            }
            case AccountLife.Live live -> { }
        }

        DeletableAccount deletable = roleChangeValidator.requireDeletable(user);

        Instant now = clock.instant();
        Instant scheduledDeleteAt = now.plus(Duration.ofDays(gracePeriodDays));
        WrittenAccount written = WrittenAccount.of(deletable.getUserId(),
                WriteOutcome.of(userRepository.softDelete(deletable.getUserId(), now, scheduledDeleteAt)));
        FreshnessDeclarations.declare(new FreshnessScope.User(written.userId()));

        participants.forEach(participant -> participant.accountDeactivated(userId));
        sessionEndHandler.endAllSessions(userId);
        log.info("User {} requested account deletion", userId);

        return scheduledDeleteAt;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void reactivateAccount(Long userId) {
        User user = userRepository.findWithLockById(userId)
                .orElseThrow(() -> new UserNotFoundException(userId));

        switch (user.life()) {
            case AccountLife.Live live -> { }
            case AccountLife.Deactivated deactivated -> {
                WrittenAccount written = WrittenAccount.of(userId,
                        WriteOutcome.of(userRepository.reactivate(userId, clock.instant())));
                FreshnessDeclarations.declare(new FreshnessScope.User(written.userId()));
                participants.forEach(participant -> participant.accountReactivated(userId));
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PurgeOutcome performHardDelete(Long userId, Instant cutoff) {
        return switch (Option.from(userRepository.findWithLockPurgeable(userId, cutoff))) {
            case Option.None<User>() -> PurgeOutcome.NO_LONGER_ELIGIBLE;
            case Option.Some<User>(User user) -> {
                try {
                    sessionEndHandler.endAllSessions(userId);
                } catch (DataAccessException e) {
                    log.warn("Token invalidation unavailable for purged user {}; tokens lapse at expiry",
                            userId, e);
                }

                participants.forEach(participant -> participant.reassignToSentinel(userId, SENTINEL_USER_ID));
                participants.forEach(participant -> participant.deleteOwnedData(userId));

                // The user row's CASCADE removes the planner cores and their FK-bearing children.
                userRepository.delete(user);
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
