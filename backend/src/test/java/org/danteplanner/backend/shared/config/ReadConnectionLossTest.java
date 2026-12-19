package org.danteplanner.backend.shared.config;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.exception.ReadTemporarilyUnavailableException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ReadConnectionLossTest {

    private static final String HIKARI_CLOSED_MESSAGE = "Connection is closed";
    private static final String COMMUNICATIONS_LINK_FAILURE = "08S01";
    private static final String SYNTAX_ERROR = "42000";

    @Test
    void setAutoCommit_WhenThePoolClosedTheConnectionWithoutAState_ThrowsAReadUnavailableConnectionLoss() {
        Connection read = ReadConnectionLoss.typed(failingWith(new SQLException(HIKARI_CLOSED_MESSAGE), true));

        Throwable thrown = catchThrowable(() -> read.setAutoCommit(false));

        assertThat(thrown).isInstanceOf(SQLTransientConnectionException.class);
        assertThat(((SQLException) thrown).getSQLState()).isEqualTo("08003");
        assertThat(thrown.getCause()).isInstanceOf(ReadTemporarilyUnavailableException.class);
    }

    @Test
    void setAutoCommit_WhenTheDriverReportsACommunicationsFailure_KeepsItsState() {
        Connection read = ReadConnectionLoss.typed(
                failingWith(new SQLException("Communications link failure", COMMUNICATIONS_LINK_FAILURE), false));

        Throwable thrown = catchThrowable(() -> read.setAutoCommit(false));

        assertThat(thrown).isInstanceOf(SQLTransientConnectionException.class);
        assertThat(((SQLException) thrown).getSQLState()).isEqualTo(COMMUNICATIONS_LINK_FAILURE);
        assertThat(thrown.getCause()).isInstanceOf(ReadTemporarilyUnavailableException.class);
    }

    @Test
    void prepareStatement_WhenALiveConnectionRefusesTheStatement_RethrowsTheFailureUnchanged() {
        SQLException refused = new SQLException("You have an error in your SQL syntax", SYNTAX_ERROR);
        Connection read = ReadConnectionLoss.typed(failingWith(refused, false));

        Throwable thrown = catchThrowable(() -> read.prepareStatement("SELEC 1"));

        assertThat(thrown).isSameAs(refused);
    }

    private static Connection failingWith(SQLException failure, boolean closed) {
        return (Connection) Proxy.newProxyInstance(ReadConnectionLossTest.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("isClosed")) {
                        return closed;
                    }
                    throw failure;
                });
    }
}
