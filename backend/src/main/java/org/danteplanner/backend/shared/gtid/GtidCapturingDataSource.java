package org.danteplanner.backend.shared.gtid;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.stream.Stream;

import org.springframework.jdbc.datasource.AbstractDataSource;

import com.mysql.cj.jdbc.JdbcConnection;
import com.mysql.cj.protocol.ServerSessionStateController;
import com.mysql.cj.protocol.ServerSessionStateController.ServerSessionStateChanges;
import com.mysql.cj.protocol.ServerSessionStateController.SessionStateChangesListener;

/** Connector/J holds session-state listeners through weak references, so this data source holds its listener. */
public class GtidCapturingDataSource extends AbstractDataSource {

    private final TrackedPrimary primary;
    private final GtidWriteCapture capture;
    private final SessionStateChangesListener listener;

    public GtidCapturingDataSource(TrackedPrimary primary, GtidWriteCapture capture) {
        this.primary = primary;
        this.capture = capture;
        this.listener = this::recordOwnGtids;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection lent = primary.pool().getConnection();
        listenTo(lent);
        return lent;
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        Connection lent = primary.pool().getConnection(username, password);
        listenTo(lent);
        return lent;
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? iface.cast(this) : primary.pool().unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || primary.pool().isWrapperFor(iface);
    }

    private void listenTo(Connection lent) throws SQLException {
        lent.unwrap(JdbcConnection.class).getServerSessionStateController().addSessionStateChangesListener(listener);
    }

    private void recordOwnGtids(ServerSessionStateChanges changes) {
        ownGtidsOf(changes).forEach(capture::recordCommit);
    }

    static Stream<String> ownGtidsOf(ServerSessionStateChanges changes) {
        return changes.getSessionStateChangesList().stream()
                .filter(change -> change.getType() == ServerSessionStateController.SESSION_TRACK_GTIDS)
                .flatMap(change -> change.getValues().stream().limit(1))
                .filter(value -> !value.isBlank());
    }
}
