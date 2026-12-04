package org.danteplanner.backend.shared.ratelimit;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class RefusedSubjectsTest {

    private static final ChargeKey.User USER_ON_CRUD = new ChargeKey.User(7L, "planner");
    private static final ChargeKey.User SAME_USER_ON_COMMENT = new ChargeKey.User(7L, "comment");
    private static final ChargeKey.User OTHER_USER = new ChargeKey.User(8L, "planner");
    private static final ChargeKey.Client CLIENT = new ChargeKey.Client("203.0.113.7", "auth");
    private static final ChargeKey.Client CLIENT_SPELLED_AS_THE_USER = new ChargeKey.Client("7", "public-read");

    private final AtomicLong nanos = new AtomicLong();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final RefusedSubjects subjects = new RefusedSubjects(registry, nanos::get);

    @Test
    void distinctWithinWindow_WhenOneSubjectIsRefusedFiveTimes_CountsOne() {
        for (int refusal = 0; refusal < 5; refusal++) {
            subjects.record(USER_ON_CRUD);
        }

        assertThat(subjects.distinctWithinWindow()).isEqualTo(1);
    }

    @Test
    void distinctWithinWindow_WhenThreeSubjectsAreRefused_CountsThree() {
        subjects.record(USER_ON_CRUD);
        subjects.record(OTHER_USER);
        subjects.record(CLIENT);

        assertThat(subjects.distinctWithinWindow()).isEqualTo(3);
    }

    @Test
    void distinctWithinWindow_WhenOneUserIsRefusedOnTwoEndpoints_CountsOne() {
        subjects.record(USER_ON_CRUD);
        subjects.record(SAME_USER_ON_COMMENT);

        assertThat(subjects.distinctWithinWindow()).isEqualTo(1);
    }

    @Test
    void distinctWithinWindow_WhenAClientIdentifierSpellsAUserId_CountsTwo() {
        subjects.record(USER_ON_CRUD);
        subjects.record(CLIENT_SPELLED_AS_THE_USER);

        assertThat(subjects.distinctWithinWindow()).isEqualTo(2);
    }

    @Test
    void distinctWithinWindow_WhenTheWindowPassesAfterTheOnlyRefusal_CountsNone() {
        subjects.record(USER_ON_CRUD);

        advance(RefusedSubjects.WINDOW.minusNanos(1));
        assertThat(subjects.distinctWithinWindow()).isEqualTo(1);
        advance(Duration.ofNanos(1));
        assertThat(subjects.distinctWithinWindow()).isZero();
    }

    @Test
    void distinctWithinWindow_WhenASubjectIsRefusedAgainInsideTheWindow_RestartsItsWindow() {
        subjects.record(USER_ON_CRUD);
        advance(Duration.ofMinutes(4));
        subjects.record(USER_ON_CRUD);

        advance(Duration.ofMinutes(2));
        assertThat(subjects.distinctWithinWindow()).isEqualTo(1);
        advance(Duration.ofMinutes(3));
        assertThat(subjects.distinctWithinWindow()).isZero();
    }

    @Test
    void distinctWithinWindow_WhenMoreSubjectsThanTheBoundAreRefused_StaysAtTheBound() {
        for (long userId = 0; userId < RefusedSubjects.MAXIMUM_SUBJECTS + 100; userId++) {
            subjects.record(new ChargeKey.User(userId, "planner"));
        }

        assertThat(subjects.distinctWithinWindow()).isEqualTo(RefusedSubjects.MAXIMUM_SUBJECTS);
    }

    @Test
    void refusedSubjectsGauge_WhenSubjectsAreRefused_ReadsTheDistinctCount() {
        assertThat(gauge()).isZero();

        subjects.record(USER_ON_CRUD);
        subjects.record(CLIENT);

        assertThat(gauge()).isEqualTo(2.0);
    }

    private double gauge() {
        return registry.get(RefusedSubjects.REFUSED_SUBJECTS_GAUGE).gauge().value();
    }

    private void advance(Duration by) {
        nanos.addAndGet(by.toNanos());
    }
}
