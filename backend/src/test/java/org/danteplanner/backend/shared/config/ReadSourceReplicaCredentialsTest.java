package org.danteplanner.backend.shared.config;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.config.ReadSourceProperties.Source;
import org.danteplanner.backend.shared.config.ReadSourceProperties.Source.Endpoint.Replica;
import org.danteplanner.backend.shared.failure.Option;

import static org.assertj.core.api.Assertions.assertThat;

class ReadSourceReplicaCredentialsTest {

    private static final String REPLICA = "replica";
    private static final String REPLICA_URL = "jdbc:mysql://replica:3306/app";
    private static final ReadSourcesConfig.Credentials PRIMARY =
            new ReadSourcesConfig.Credentials("jdbc:mysql://primary:3306/app", "primaryUser", "primaryPw");

    @Test
    void endpoint_WhenBothAreEmpty_IsAReplicaWithNeither() {
        assertThat(new Source(REPLICA, REPLICA_URL, "", "").endpoint())
                .isEqualTo(new Replica(REPLICA_URL, new Option.None<>(), new Option.None<>()));
    }

    @Test
    void endpoint_WhenOnlyTheUsernameIsGiven_IsAReplicaWithOnlyTheUsername() {
        assertThat(new Source(REPLICA, REPLICA_URL, "replicaUser", "").endpoint())
                .isEqualTo(new Replica(REPLICA_URL, new Option.Some<>("replicaUser"), new Option.None<>()));
    }

    @Test
    void endpoint_WhenOnlyThePasswordIsGiven_IsAReplicaWithOnlyThePassword() {
        assertThat(new Source(REPLICA, REPLICA_URL, "", "replicaPw").endpoint())
                .isEqualTo(new Replica(REPLICA_URL, new Option.None<>(), new Option.Some<>("replicaPw")));
    }

    @Test
    void endpoint_WhenBothAreGiven_IsAReplicaWithBoth() {
        assertThat(new Source(REPLICA, REPLICA_URL, "replicaUser", "replicaPw").endpoint())
                .isEqualTo(new Replica(REPLICA_URL, new Option.Some<>("replicaUser"), new Option.Some<>("replicaPw")));
    }

    @Test
    void overriddenBy_WhenTheReplicaLeavesBothEmpty_InheritsThePrimarysOnTheReplicaUrl() {
        Replica replica = (Replica) new Source(REPLICA, REPLICA_URL, "", "").endpoint();

        assertThat(PRIMARY.overriddenBy(replica))
                .isEqualTo(new ReadSourcesConfig.Credentials(REPLICA_URL, "primaryUser", "primaryPw"));
    }

    @Test
    void overriddenBy_WhenTheReplicaGivesBoth_UsesTheReplicas() {
        Replica replica = (Replica) new Source(REPLICA, REPLICA_URL, "replicaUser", "replicaPw").endpoint();

        assertThat(PRIMARY.overriddenBy(replica))
                .isEqualTo(new ReadSourcesConfig.Credentials(REPLICA_URL, "replicaUser", "replicaPw"));
    }
}
