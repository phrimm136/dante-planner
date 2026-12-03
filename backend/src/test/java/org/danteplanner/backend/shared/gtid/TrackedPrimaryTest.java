package org.danteplanner.backend.shared.gtid;

import javax.sql.DataSource;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
class TrackedPrimaryTest {

    @Mock
    private DataSource pool;

    @ParameterizedTest
    @CsvSource({"OWN_GTID, true", "own_gtid, true"})
    void of_WhenThePrimaryReportsOwnGtids_HoldsThePool(String serverTracker, boolean driverTracks) {
        TrackedPrimary primary = TrackedPrimary.of(new TrackingFacts(serverTracker, driverTracks), pool);

        assertThat(primary.pool()).isSameAs(pool);
    }

    @ParameterizedTest
    @CsvSource({"OFF, true", "ALL_GTIDS, true", "OWN_GTID, false"})
    void of_WhenThePrimaryDoesNotReportOwnGtids_Throws(String serverTracker, boolean driverTracks) {
        TrackingFacts facts = new TrackingFacts(serverTracker, driverTracks);

        assertThatThrownBy(() -> TrackedPrimary.of(facts, pool))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith(TrackedPrimary.UNTRACKED_MESSAGE);
    }
}
