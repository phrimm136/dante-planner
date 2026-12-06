package org.danteplanner.backend.shared.config;

import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.failure.Option;

import static org.assertj.core.api.Assertions.assertThat;

class ChosenReadSourceTest {

    private static final ReadSourceSelector.Source PRIMARY = source(ReadSourceProperties.PRIMARY,
            ReadSourceSelector.Authority.PRIMARY);
    private static final ReadSourceSelector.Source OTHER_PRIMARY = source("other-primary",
            ReadSourceSelector.Authority.PRIMARY);
    private static final ReadSourceSelector.Source REPLICA = source("seoul-replica",
            ReadSourceSelector.Authority.REPLICA);
    private static final ReadSourceSelector.Source OTHER_REPLICA = source("oregon-replica",
            ReadSourceSelector.Authority.REPLICA);

    private static ReadSourceSelector.Source source(String name, ReadSourceSelector.Authority authority) {
        return new ReadSourceSelector.Source(name, authority, new SimpleDriverDataSource(),
                CircuitBreaker.ofDefaults(name));
    }

    @Test
    void recordedDecision_WhenNothingIsChosen_IsTheCandidate() {
        assertThat(ChosenReadSource.recordedDecision(new Option.None<>(), REPLICA)).isSameAs(REPLICA);
    }

    @Test
    void recordedDecision_WhenThePrimaryIsChosenAndAReplicaIsTheCandidate_IsTheReplica() {
        assertThat(ChosenReadSource.recordedDecision(new Option.Some<>(PRIMARY), REPLICA)).isSameAs(REPLICA);
    }

    @Test
    void recordedDecision_WhenAReplicaIsChosenAndThePrimaryIsTheCandidate_KeepsTheReplica() {
        assertThat(ChosenReadSource.recordedDecision(new Option.Some<>(REPLICA), PRIMARY)).isSameAs(REPLICA);
    }

    @Test
    void recordedDecision_WhenAReplicaIsChosenAndAReplicaIsTheCandidate_KeepsTheChosen() {
        assertThat(ChosenReadSource.recordedDecision(new Option.Some<>(REPLICA), OTHER_REPLICA)).isSameAs(REPLICA);
    }

    @Test
    void recordedDecision_WhenAPrimaryIsChosenAndAPrimaryIsTheCandidate_KeepsTheChosen() {
        assertThat(ChosenReadSource.recordedDecision(new Option.Some<>(PRIMARY), OTHER_PRIMARY)).isSameAs(PRIMARY);
    }
}
