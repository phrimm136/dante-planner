package org.danteplanner.backend.shared.sse;

import java.time.Duration;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StreamSpreadTest {

    private static final int DRAWS = 10_000;
    private static final long SEED = 20261201L;

    @Test
    void lifetime_WhenTheGeneratorDrawsItsLowest_IsFortyFiveMinutes() {
        assertThat(new UniformStreamSpread(Pinned.LOWEST).lifetime()).isEqualTo(Duration.ofMinutes(45));
    }

    @Test
    void lifetime_WhenTheGeneratorDrawsItsHighest_IsSeventyFiveMinutes() {
        assertThat(new UniformStreamSpread(Pinned.HIGHEST).lifetime()).isEqualTo(Duration.ofMinutes(75));
    }

    @Test
    void drainRetry_WhenTheGeneratorDrawsItsLowest_IsZero() {
        assertThat(new UniformStreamSpread(Pinned.LOWEST).drainRetry()).isEqualTo(Duration.ZERO);
    }

    @Test
    void drainRetry_WhenTheGeneratorDrawsItsHighest_IsThirtySeconds() {
        assertThat(new UniformStreamSpread(Pinned.HIGHEST).drainRetry()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void draws_WhenTakenFromASeededGenerator_StayInsideBothRanges() {
        UniformStreamSpread spread = new UniformStreamSpread(new SplittableRandom(SEED));

        IntStream.range(0, DRAWS).forEach(i -> {
            assertThat(spread.lifetime()).isBetween(Duration.ofMinutes(45), Duration.ofMinutes(75));
            assertThat(spread.drainRetry()).isBetween(Duration.ZERO, Duration.ofSeconds(30));
        });
    }

    private enum Pinned implements RandomGenerator {
        LOWEST,
        HIGHEST;

        @Override
        public long nextLong() {
            throw new UnsupportedOperationException("only bounded draws are pinned");
        }

        @Override
        public long nextLong(long origin, long bound) {
            return switch (this) {
                case LOWEST -> origin;
                case HIGHEST -> bound - 1;
            };
        }
    }
}
