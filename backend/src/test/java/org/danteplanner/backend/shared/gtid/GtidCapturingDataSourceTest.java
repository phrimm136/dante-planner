package org.danteplanner.backend.shared.gtid;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import java.util.stream.Stream;

import javax.sql.DataSource;

import com.mysql.cj.jdbc.JdbcConnection;
import com.mysql.cj.protocol.ServerSessionStateController;
import com.mysql.cj.protocol.ServerSessionStateController.ServerSessionStateChanges;
import com.mysql.cj.protocol.ServerSessionStateController.SessionStateChange;
import com.mysql.cj.protocol.ServerSessionStateController.SessionStateChangesListener;
import com.zaxxer.hikari.HikariDataSource;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Unwrap delegation: Boot's pool-metrics binder reaches a Hikari pool by unwrapping the datasource
 * bean, so a wrapper that dead-ends {@code unwrap} costs every {@code hikaricp_*} meter.
 */
@ExtendWith(MockitoExtension.class)
class GtidCapturingDataSourceTest {

    private static final String U = "3e11fa47-71ca-11e1-9e33-c80aa9429562";

    private final GtidWriteCapture capture = new GtidWriteCapture(new SimpleMeterRegistry());

    @Mock
    private DataSource pool;

    @Mock
    private Connection firstLent;

    @Mock
    private Connection secondLent;

    @Mock
    private JdbcConnection firstPhysical;

    @Mock
    private JdbcConnection secondPhysical;

    /** Answers only for {@link HikariDataSource}, the interface Boot's pool-metrics binder asks for. */
    private static final class StubDataSource implements DataSource {

        private final HikariDataSource pool = new HikariDataSource();

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(pool)) {
                return iface.cast(pool);
            }
            throw new SQLException("not a wrapper for " + iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return iface.isInstance(pool);
        }

        @Override
        public Connection getConnection() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Connection getConnection(String username, String password) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }
    }

    private static final class RecordingController implements ServerSessionStateController {

        private final List<SessionStateChangesListener> listeners = new ArrayList<>();

        @Override
        public void addSessionStateChangesListener(SessionStateChangesListener listener) {
            listeners.add(listener);
        }
    }

    private GtidCapturingDataSource capturing(DataSource delegate) {
        return new GtidCapturingDataSource(TrackedPrimary.parse(new TrackingFacts("OWN_GTID", true), delegate), capture);
    }

    @Test
    void unwrap_WhenDelegateCarriesTheInterface_ReturnsTheDelegatesPool() throws SQLException {
        StubDataSource delegate = new StubDataSource();
        GtidCapturingDataSource dataSource = capturing(delegate);

        assertThat(dataSource.unwrap(HikariDataSource.class))
                .isSameAs(delegate.unwrap(HikariDataSource.class));
    }

    @Test
    void unwrap_WhenInterfaceMatchesTheWrapper_ReturnsItself() throws SQLException {
        GtidCapturingDataSource dataSource = capturing(new StubDataSource());

        assertThat(dataSource.unwrap(GtidCapturingDataSource.class)).isSameAs(dataSource);
    }

    @Test
    void unwrap_WhenNeitherSideCarriesTheInterface_Throws() {
        GtidCapturingDataSource dataSource = capturing(new StubDataSource());

        assertThatThrownBy(() -> dataSource.unwrap(Runnable.class))
                .isInstanceOf(SQLException.class)
                .hasMessage("not a wrapper for interface java.lang.Runnable");
    }

    @Test
    void isWrapperFor_WhenDelegateCarriesTheInterface_ReturnsTrue() throws SQLException {
        GtidCapturingDataSource dataSource = capturing(new StubDataSource());

        assertThat(dataSource.isWrapperFor(HikariDataSource.class)).isTrue();
        assertThat(dataSource.isWrapperFor(GtidCapturingDataSource.class)).isTrue();
        assertThat(dataSource.isWrapperFor(Runnable.class)).isFalse();
    }

    static Stream<Arguments> statementResponses() {
        return Stream.of(
                Arguments.of(List.of(), List.of()),
                Arguments.of(List.of(change(ServerSessionStateController.SESSION_TRACK_SCHEMA, "it")), List.of()),
                Arguments.of(List.of(new SessionStateChange(ServerSessionStateController.SESSION_TRACK_GTIDS)),
                        List.of()),
                Arguments.of(List.of(change(ServerSessionStateController.SESSION_TRACK_GTIDS, "")), List.of()),
                Arguments.of(List.of(change(ServerSessionStateController.SESSION_TRACK_GTIDS, U + ":7")),
                        List.of(U + ":7")),
                Arguments.of(List.of(change(ServerSessionStateController.SESSION_TRACK_SCHEMA, "it"),
                        change(ServerSessionStateController.SESSION_TRACK_GTIDS, U + ":7")), List.of(U + ":7")));
    }

    private static SessionStateChange change(int type, String value) {
        return new SessionStateChange(type).addValue(value);
    }

    @ParameterizedTest
    @MethodSource("statementResponses")
    void ownGtidsOf_WhenAStatementResponseIsRead_YieldsOnlyItsOwnGtids(
            List<SessionStateChange> changes, List<String> ownGtids) {
        ServerSessionStateChanges response = () -> changes;

        assertThat(GtidCapturingDataSource.ownGtidsOf(response).toList()).isEqualTo(ownGtids);
    }

    @Test
    void getConnection_WhenTwoConnectionsAreLent_RegistersTheSameListenerOnEach() throws SQLException {
        RecordingController firstController = new RecordingController();
        RecordingController secondController = new RecordingController();
        when(pool.getConnection()).thenReturn(firstLent, secondLent);
        when(firstLent.unwrap(JdbcConnection.class)).thenReturn(firstPhysical);
        when(secondLent.unwrap(JdbcConnection.class)).thenReturn(secondPhysical);
        when(firstPhysical.getServerSessionStateController()).thenReturn(firstController);
        when(secondPhysical.getServerSessionStateController()).thenReturn(secondController);
        GtidCapturingDataSource dataSource = capturing(pool);

        Connection first = dataSource.getConnection();
        Connection second = dataSource.getConnection();

        assertThat(firstController.listeners).hasSize(1);
        assertThat(secondController.listeners).hasSize(1);
        assertThat(firstController.listeners.getFirst()).isSameAs(secondController.listeners.getFirst());
        assertThat(first).isSameAs(firstLent);
        assertThat(second).isSameAs(secondLent);
    }
}
