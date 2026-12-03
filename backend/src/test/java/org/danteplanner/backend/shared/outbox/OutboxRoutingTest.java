package org.danteplanner.backend.shared.outbox;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.danteplanner.backend.shared.outbox.scheduler.DomainEventRelay;
import org.danteplanner.backend.shared.outbox.service.DomainEventDispatcher;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The declarations the outbox cannot be refactored out of.
 *
 * <p>An untransacted scan inherits
 * {@code SimpleJpaRepository}'s {@code readOnly = true}, which is this tree's replica-routing
 * signal, and the recovery scan would then ask a lagging replica which rows still need recovering —
 * silently concluding there are none. A lease taken or released inside a caller's transaction
 * commits or rolls back with that caller: the attempt count is erased by the caller's rollback, or
 * the lease stays held until it expires.</p>
 */
class OutboxRoutingTest {

    @Test
    void pendingEventIds_WhenDeclared_IsTransactionalAndNotReadOnly() throws NoSuchMethodException {
        Method scan = DomainEventDispatcher.class.getMethod(
                "pendingEventIds", Instant.class, int.class);

        Transactional declared = scan.getAnnotation(Transactional.class);

        assertThat(declared)
                .as("without a transaction the scan inherits the repository's readOnly=true and "
                        + "routes to the replica, where an unreplicated row reads as nothing to do")
                .isNotNull();
        assertThat(declared.readOnly())
                .as("readOnly is the replica-routing signal, not an optimization")
                .isFalse();
    }

    @Test
    void take_WhenDeclared_RunsRequiresNew() throws NoSuchMethodException {
        Method take = DomainEventLeases.class.getMethod("take", long.class);

        Transactional declared = take.getAnnotation(Transactional.class);

        assertThat(declared).isNotNull();
        assertThat(declared.propagation())
                .as("joined to a caller's transaction, the attempt is erased when that caller rolls "
                        + "back, and the relay never stops retrying the row")
                .isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void release_WhenDeclared_RunsRequiresNew() throws NoSuchMethodException {
        Method release = DomainEventLeases.class.getMethod(
                "release", long.class, DomainEventLeases.LeaseOutcome.Taken.class);

        Transactional declared = release.getAnnotation(Transactional.class);

        assertThat(declared).isNotNull();
        assertThat(declared.propagation())
                .as("joined to a caller's transaction, the release is undone when that caller rolls "
                        + "back, and the event waits out its lease")
                .isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void dispatchPendingEvents_WhenDeclared_CarriesNoSchedulerLock() throws NoSuchMethodException {
        Method relay = DomainEventRelay.class.getMethod("dispatchPendingEvents");

        assertThat(relay.getAnnotation(SchedulerLock.class))
                .as("a lock store that cannot be reached stops the relay that exists to outlive it")
                .isNull();
    }
}
