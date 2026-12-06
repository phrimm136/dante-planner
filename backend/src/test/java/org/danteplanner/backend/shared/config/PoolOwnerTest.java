package org.danteplanner.backend.shared.config;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PoolOwnerTest {

    private static final String REPLICA_URL = "jdbc:mysql://127.0.0.1:2/planner";
    private static final ReadSourceProperties.Source PRIMARY =
            new ReadSourceProperties.Source(ReadSourceProperties.PRIMARY, "", "", "");
    private static final ReadSourceProperties.Source REPLICA =
            new ReadSourceProperties.Source("seoul-replica", REPLICA_URL, "", "");

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void of_WhenTheNameIsBlank_IsUnnamed(String name) {
        ReadSourceProperties.Source unnamed = new ReadSourceProperties.Source(name, REPLICA_URL, "", "");

        assertThat(PoolOwner.of(unnamed, List.of(unnamed, PRIMARY))).isEqualTo(PoolOwner.UNNAMED);
    }

    @Test
    void of_WhenThePrimaryReadsFirst_IsThePrimaryPool() {
        assertThat(PoolOwner.of(PRIMARY, List.of(PRIMARY, REPLICA))).isEqualTo(PoolOwner.PRIMARY_POOL);
    }

    @Test
    void of_WhenThePrimaryReadsAfterAReplica_IsItsOwnPool() {
        assertThat(PoolOwner.of(PRIMARY, List.of(REPLICA, PRIMARY))).isEqualTo(PoolOwner.OWN_POOL);
    }

    @Test
    void of_WhenAReplicaReadsFirst_IsItsOwnPool() {
        assertThat(PoolOwner.of(REPLICA, List.of(REPLICA, PRIMARY))).isEqualTo(PoolOwner.OWN_POOL);
    }

    @Test
    void of_WhenAReplicaReadsAfterThePrimary_IsItsOwnPool() {
        assertThat(PoolOwner.of(REPLICA, List.of(PRIMARY, REPLICA))).isEqualTo(PoolOwner.OWN_POOL);
    }
}
