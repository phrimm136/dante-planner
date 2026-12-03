package org.danteplanner.backend.shared.gtid;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.jdbc.JdbcConnection;

import org.danteplanner.backend.shared.failure.Option;

public record TrackingFacts(String serverTracker, boolean driverTracks) {

    private static final String SERVER_TRACKER_SQL = "SELECT @@session_track_gtids";

    public static TrackingFacts read(DataSource pool) throws SQLException {
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(SERVER_TRACKER_SQL)) {
            if (!rs.next()) {
                throw new SQLException(SERVER_TRACKER_SQL + " returned no row");
            }
            String serverTracker = Option.fromNullable(rs.getString(1))
                    .orElseThrow(() -> new SQLException(SERVER_TRACKER_SQL + " returned NULL"));
            boolean driverTracks = connection.unwrap(JdbcConnection.class).getPropertySet()
                    .getBooleanProperty(PropertyKey.trackSessionState).getValue();
            return new TrackingFacts(serverTracker, driverTracks);
        }
    }
}
