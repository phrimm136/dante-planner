package org.danteplanner.backend.shared.gtid;

import javax.sql.DataSource;

import org.danteplanner.backend.shared.failure.Parsed;

@Parsed
public record TrackedPrimary(DataSource pool) {

    public static final String UNTRACKED_MESSAGE =
            "the primary must report own GTIDs: set session_track_gtids=OWN_GTID on the server and "
                    + "trackSessionState=true on the JDBC url";

    private static final String OWN_GTID = "OWN_GTID";

    public static TrackedPrimary parse(TrackingFacts facts, DataSource pool) {
        if (!(facts.driverTracks() && OWN_GTID.equalsIgnoreCase(facts.serverTracker()))) {
            throw new IllegalStateException(UNTRACKED_MESSAGE + "; read session_track_gtids="
                    + facts.serverTracker() + ", trackSessionState=" + facts.driverTracks());
        }
        return new TrackedPrimary(pool);
    }
}
