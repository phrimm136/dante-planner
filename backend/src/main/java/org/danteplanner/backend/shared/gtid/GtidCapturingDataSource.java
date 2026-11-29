package org.danteplanner.backend.shared.gtid;

import lombok.extern.slf4j.Slf4j;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.AbstractDataSource;

import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.jdbc.JdbcConnection;
import com.mysql.cj.protocol.ServerSessionStateController;
import com.mysql.cj.protocol.ServerSessionStateController.SessionStateChange;

import org.danteplanner.backend.shared.MutableState;

/**
 * <p>The GTID a transaction commits is announced on the OK packet of that transaction's
 * {@code COMMIT}, and the driver keeps it as session state on the connection that received it.
 * Reading it requires the connection that committed — not a connection, not the transaction's
 * nominal connection, but that physical one.</p>
 *
 * <p>A lookup through {@code DataSourceUtils} answers "give me a connection", which under JPA is
 * not the connection Hibernate committed on — its handle is never materialised, so unwrapping it
 * borrows a fresh pooled connection carrying no session state.</p>
 */
@Slf4j
public class GtidCapturingDataSource extends AbstractDataSource {


    private static final String GLOBAL_GTID_SQL = "SELECT @@gtid_executed";
    private static final String NO_GTIDS = "";
    private static final String TRACKER_PROBE_SQL = "SELECT @@session_track_gtids";
    private static final String COMMIT = "commit";
    private static final String OWN_GTID = "OWN_GTID";

    private final DataSource delegate;
    private final GtidWriteCapture capture;

    /**
     * {@code session_track_gtids} and the driver's {@code trackSessionState} are both fixed at
     * connect time, so one probe per connection is authoritative for its lifetime.
     */
    @MutableState
    private final Map<JdbcConnection, SessionTracker> trackerByConnection =
            Collections.synchronizedMap(new WeakHashMap<>());

    public GtidCapturingDataSource(DataSource delegate, GtidWriteCapture capture) {
        this.delegate = delegate;
        this.capture = capture;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(delegate.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(delegate.getConnection(username, password));
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return iface.isInstance(this) ? iface.cast(this) : delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }

    private Connection wrap(Connection target) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> invoke(target, method, args));
    }

    private Object invoke(Connection target, Method method, Object[] args) throws Throwable {
        Object result;
        try {
            result = method.invoke(target, args);
        } catch (InvocationTargetException e) {
            // Unwrap, or every SQLException reaches the caller as an InvocationTargetException.
            throw e.getTargetException();
        }
        if (COMMIT.equals(method.getName()) && (args == null || args.length == 0)) {
            captureCommittedGtid(target);
        }
        return result;
    }

    private void captureCommittedGtid(Connection target) {
        if (!capture.isWindowOpen()) {
            return;
        }
        try {
            // MUST be the first call on this connection after commit(). Connector/J replaces the
            // stored session-state changes on EVERY OK packet, so any intervening round trip wipes
            // the tracker — including Connection.isReadOnly(), which queries
            // @@session.transaction_read_only unless useLocalSessionState is on.
            switch (OwnGtid.of(readOwnGtid(target))) {
                case OwnGtid.Named named -> {
                    capture.recordCommit(named.gtid(), GtidOrigin.TRACKER);
                    return;
                }
                case OwnGtid.None none -> { }
            }
            if (target.isReadOnly()) {
                return;
            }
            probeTrackerOnceThenRecordGlobalUnlessTracked(target);
        } catch (SQLException e) {
            log.warn("Could not capture the committed GTID for the freshness markers", e);
        }
    }

    private sealed interface OwnGtid {

        record Named(String gtid) implements OwnGtid {
        }

        record None() implements OwnGtid {
        }

        static OwnGtid of(List<String> values) {
            return values.isEmpty() ? new None() : new Named(values.getFirst());
        }
    }

    private List<String> readOwnGtid(Connection target) throws SQLException {
        ServerSessionStateController controller =
                target.unwrap(JdbcConnection.class).getServerSessionStateController();
        List<SessionStateChange> changes =
                controller.getSessionStateChanges().getSessionStateChangesList();
        for (SessionStateChange change : changes) {
            if (change.getType() == ServerSessionStateController.SESSION_TRACK_GTIDS
                    && !change.getValues().isEmpty()) {
                return change.getValues();
            }
        }
        return List.of();
    }

    private enum SessionTracker {
        NAMES_OWN_GTID,
        SILENT;

        static SessionTracker of(boolean driverTracks, String serverTracker) {
            return driverTracks && OWN_GTID.equalsIgnoreCase(serverTracker) ? NAMES_OWN_GTID : SILENT;
        }
    }

    private void probeTrackerOnceThenRecordGlobalUnlessTracked(Connection target) throws SQLException {
        JdbcConnection physical = target.unwrap(JdbcConnection.class);
        SessionTracker tracker = trackerByConnection.get(physical);
        if (tracker == null) {
            boolean driverTracks =
                    physical.getPropertySet().getBooleanProperty(PropertyKey.trackSessionState).getValue();
            tracker = SessionTracker.of(driverTracks, serverTracker(target));
            trackerByConnection.put(physical, tracker);
        }
        switch (tracker) {
            case NAMES_OWN_GTID -> { }
            case SILENT -> capture.recordCommit(readGlobalGtidExecuted(target), GtidOrigin.FALLBACK);
        }
    }

    private static String serverTracker(Connection target) throws SQLException {
        try (Statement statement = target.createStatement();
                java.sql.ResultSet rs = statement.executeQuery(TRACKER_PROBE_SQL)) {
            if (!rs.next()) {
                throw new SQLException("session_track_gtids probe returned no row");
            }
            return Objects.requireNonNull(rs.getString(1), TRACKER_PROBE_SQL);
        }
    }

    private String readGlobalGtidExecuted(Connection target) throws SQLException {
        try (Statement statement = target.createStatement();
                java.sql.ResultSet rs = statement.executeQuery(GLOBAL_GTID_SQL)) {
            return rs.next() ? rs.getString(1) : NO_GTIDS;
        }
    }
}
