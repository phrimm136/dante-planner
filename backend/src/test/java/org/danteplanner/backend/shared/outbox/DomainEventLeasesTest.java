package org.danteplanner.backend.shared.outbox;

import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases.Attempt;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases.LeaseOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DomainEventLeasesTest {

    private static final long EVENT_ID = 7L;
    private static final Instant NOW = Instant.parse("2026-01-15T12:00:00.123456789Z");
    private static final Instant NOW_AT_MICROS = Instant.parse("2026-01-15T12:00:00.123456Z");
    private static final Instant UNTIL = Instant.parse("2026-01-15T12:01:00.123456Z");

    @Mock
    private DomainEventRepository events;

    private DomainEventLeases leases;

    @BeforeEach
    void setUp() {
        leases = new DomainEventLeases(events, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(1));
    }

    @Test
    void attempt_WhenBelowTheCap_IsSpare() {
        assertThat(Attempt.parse(9, 10)).isEqualTo(new Attempt.Spare(9));
    }

    @Test
    void attempt_WhenAtTheCap_IsTheLast() {
        assertThat(Attempt.parse(10, 10)).isEqualTo(new Attempt.Last(10));
    }

    @Test
    void attempt_WhenAboveTheCap_IsRejected() {
        assertThatThrownBy(() -> Attempt.parse(11, 10)).isInstanceOf(IllegalStateException.class)
                .hasMessage("attempt 11 is past the cap of 10");
    }

    @Test
    void take_WhenTheRowIsFree_LeasesItForTheDurationFromAMicrosecondBoundary() {
        when(events.tryLease(EVENT_ID, NOW_AT_MICROS, UNTIL, 10)).thenReturn(1);
        when(events.attemptsOf(EVENT_ID)).thenReturn(Optional.of(3));

        LeaseOutcome outcome = leases.take(EVENT_ID);

        assertThat(outcome).isEqualTo(new LeaseOutcome.Taken(new Attempt.Spare(3), UNTIL));
        verify(events).tryLease(EVENT_ID, NOW_AT_MICROS, UNTIL, 10);
    }

    @Test
    void take_WhenNoRowMatched_IsRefusedAndReadsNoAttemptCount() {
        when(events.tryLease(EVENT_ID, NOW_AT_MICROS, UNTIL, 10)).thenReturn(0);

        LeaseOutcome outcome = leases.take(EVENT_ID);

        assertThat(outcome).isEqualTo(new LeaseOutcome.Refused());
        verify(events, never()).attemptsOf(anyLong());
    }

    @Test
    void release_WhenGivenALease_FreesTheRowStillHoldingThatLease() {
        leases.release(EVENT_ID, new LeaseOutcome.Taken(new Attempt.Spare(3), UNTIL));

        verify(events).releaseLease(EVENT_ID, UNTIL);
    }
}
