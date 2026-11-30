package org.danteplanner.backend.shared.sse;

import org.danteplanner.backend.shared.exception.Problems;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

import java.util.UUID;

public class SseCapacityExceededException extends ErrorResponseException {

    private static final String ERROR_CODE = "SSE_CAPACITY_EXCEEDED";

    private sealed interface Scope {

        record Planner(UUID plannerId) implements Scope {
        }

        record Account(long userId) implements Scope {
        }
    }

    private final Scope scope;
    private final int maxConnections;

    private SseCapacityExceededException(Scope scope, int maxConnections) {
        super(HttpStatus.TOO_MANY_REQUESTS);
        Problems.fill(getBody(), ERROR_CODE, clientDetail(scope));
        getHeaders().set(HttpHeaders.RETRY_AFTER,
                String.valueOf(SseConstants.CAPACITY_RETRY_AFTER_SECONDS));
        this.scope = scope;
        this.maxConnections = maxConnections;
    }

    public static SseCapacityExceededException planner(UUID plannerId, int maxConnections) {
        return new SseCapacityExceededException(new Scope.Planner(plannerId), maxConnections);
    }

    public static SseCapacityExceededException account(long userId, int maxConnections) {
        return new SseCapacityExceededException(new Scope.Account(userId), maxConnections);
    }

    private static String clientDetail(Scope scope) {
        return switch (scope) {
            case Scope.Planner _ -> "Too many active connections for this planner";
            case Scope.Account _ -> "Too many active connections for this account";
        };
    }

    @Override
    public String getMessage() {
        String subject = switch (scope) {
            case Scope.Planner(UUID plannerId) -> "planner " + plannerId;
            case Scope.Account(long userId) -> "account of user " + userId;
        };
        return "SSE connection limit reached for " + subject + " (max " + maxConnections + ")";
    }
}
