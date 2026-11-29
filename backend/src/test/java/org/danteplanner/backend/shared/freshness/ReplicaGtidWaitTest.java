package org.danteplanner.backend.shared.freshness;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Duration;

import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReplicaGtidWaitTest {

    private static final String GTID = "3e11fa47-71ca-11e1-9e33-c80aa9429562:1-5";
    private static final Duration BOUND = Duration.ofMillis(250);
    private static final double BOUND_SECONDS = 0.25;
    private static final int WAIT_APPLIED = 0;
    private static final int WAIT_TIMED_OUT = 1;

    @Mock
    private DataSource replica;

    @Mock
    private Connection connection;

    @Mock
    private PreparedStatement statement;

    @Mock
    private ResultSet result;

    @Mock
    private ResultSetMetaData metaData;

    private void answers(int value) throws SQLException {
        when(replica.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.getMetaData()).thenReturn(metaData);
        when(metaData.getColumnCount()).thenReturn(1);
        when(result.next()).thenReturn(true, false);
        when(result.getInt(1)).thenReturn(value);
    }

    @Test
    void progress_WhenTheReplicaAppliedTheSet_IsAppliedAfterWaitingAtMostTheBoundInSeconds() throws SQLException {
        answers(WAIT_APPLIED);

        assertThat(ReplicaGtidWait.progress(new JdbcTemplate(replica), GTID, BOUND))
                .isEqualTo(FreshnessReadGuard.GtidProgress.APPLIED);

        verify(connection).prepareStatement("SELECT WAIT_FOR_EXECUTED_GTID_SET(?, ?)");
        verify(statement).setString(1, GTID);
        verify(statement).setObject(2, BOUND_SECONDS);
    }

    @Test
    void progress_WhenTheWaitTimesOut_IsNotYetApplied() throws SQLException {
        answers(WAIT_TIMED_OUT);

        assertThat(ReplicaGtidWait.progress(new JdbcTemplate(replica), GTID, BOUND))
                .isEqualTo(FreshnessReadGuard.GtidProgress.NOT_YET_APPLIED);
    }

    @Test
    void progress_WhenTheReplicaCannotBeAsked_HandsTheFailureToTheCaller() throws SQLException {
        when(replica.getConnection()).thenThrow(new SQLException("Communications link failure", "08S01"));

        assertThatThrownBy(() -> ReplicaGtidWait.progress(new JdbcTemplate(replica), GTID, BOUND))
                .isInstanceOf(DataAccessException.class)
                .hasRootCauseMessage("Communications link failure");
    }
}
