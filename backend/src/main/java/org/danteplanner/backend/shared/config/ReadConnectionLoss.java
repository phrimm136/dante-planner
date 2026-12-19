package org.danteplanner.backend.shared.config;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.Objects;

import org.danteplanner.backend.shared.exception.ReadTemporarilyUnavailableException;

final class ReadConnectionLoss implements InvocationHandler {

    private static final String CONNECTION_EXCEPTION_SQL_STATE_CLASS = "08";
    private static final String CONNECTION_DOES_NOT_EXIST_SQL_STATE = "08003";
    private static final String LOST_MESSAGE = "The read connection was lost";

    private final Connection target;

    private ReadConnectionLoss(Connection target) {
        this.target = target;
    }

    static Connection typed(Connection target) {
        return (Connection) Proxy.newProxyInstance(ReadConnectionLoss.class.getClassLoader(),
                new Class<?>[] {Connection.class}, new ReadConnectionLoss(target));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException invocation) {
            throw switch (Objects.requireNonNullElse(invocation.getCause(), invocation)) {
                case SQLException failure when isLost(failure) -> new SQLTransientConnectionException(LOST_MESSAGE,
                        lostState(failure), new ReadTemporarilyUnavailableException(failure));
                case Throwable failure -> failure;
            };
        }
    }

    private boolean isLost(SQLException failure) throws SQLException {
        return hasConnectionState(failure) || target.isClosed();
    }

    private static String lostState(SQLException failure) {
        return hasConnectionState(failure) ? failure.getSQLState() : CONNECTION_DOES_NOT_EXIST_SQL_STATE;
    }

    private static boolean hasConnectionState(SQLException failure) {
        return failure.getSQLState() != null && failure.getSQLState().startsWith(CONNECTION_EXCEPTION_SQL_STATE_CLASS);
    }
}
