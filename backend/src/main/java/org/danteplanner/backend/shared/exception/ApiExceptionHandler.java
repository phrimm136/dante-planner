package org.danteplanner.backend.shared.exception;

import io.lettuce.core.RedisException;
import io.sentry.Sentry;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.jspecify.annotations.Nullable;
import org.danteplanner.backend.shared.sse.SseCapacityExceededException;
import org.springframework.core.NestedRuntimeException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final String VALIDATION_ERROR_CODE = "VALIDATION_ERROR";
    private static final String NOT_FOUND_CODE = "NOT_FOUND";
    private static final String NOT_FOUND_DETAIL = "Resource not found";
    private static final String INTERNAL_ERROR_CODE = "INTERNAL_ERROR";
    private static final String INTERNAL_ERROR_DETAIL = "An unexpected error occurred";
    private static final String DEADLOCK_CODE = "DEADLOCK";
    private static final String DEADLOCK_DETAIL = "Database temporarily busy, please retry";
    private static final String CONCURRENT_WRITE_CODE = "CONCURRENT_WRITE";
    private static final String CONCURRENT_WRITE_DETAIL = "The resource was modified concurrently";

    public @Nullable ResponseEntity<Object> respond(
            Exception ex, ProblemDetail body, HttpHeaders headers, WebRequest request) {
        return handleExceptionInternal(ex, body, headers, HttpStatus.valueOf(body.getStatus()), request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {

        request.removeAttribute(
                HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);

        switch (HandledLogging.of(ex)) {
            case HandledLogging.Reported reported -> {
                log.warn("{}", reported.domain().getMessage());
                Sentry.captureException(reported.domain());
            }
            case HandledLogging.Warned warned -> log.warn("{}", warned.message());
            case HandledLogging.Quiet quiet -> { }
        }

        return super.handleExceptionInternal(ex, body, headers, status, request);
    }

    sealed interface HandledLogging {

        record Reported(DomainException domain) implements HandledLogging {
        }

        record Warned(String message) implements HandledLogging {
        }

        record Quiet() implements HandledLogging {
        }

        static HandledLogging of(Exception ex) {
            return switch (ex) {
                case DomainException domain when domain.reportable() -> new Reported(domain);
                case DomainException domain -> new Warned(domain.getMessage());
                case SseCapacityExceededException exceeded -> new Warned(exceeded.getMessage());
                default -> new Quiet();
            };
        }
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {

        return switch (TypeMismatchProblem.of(ex)) {
            case TypeMismatchProblem.UnreadableUuid uuid -> {
                log.warn("Invalid UUID format for parameter '{}': {}", ex.getPropertyName(), ex.getValue());
                yield respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.NOT_FOUND),
                        NOT_FOUND_CODE, NOT_FOUND_DETAIL), headers, request);
            }
            case TypeMismatchProblem.BadFormat badFormat -> {
                log.warn("Type mismatch for parameter '{}': expected {}, got {}",
                        ex.getPropertyName(), badFormat.expectedType(), ex.getValue());
                yield respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.BAD_REQUEST),
                        VALIDATION_ERROR_CODE, "Invalid parameter format"), headers, request);
            }
        };
    }

    sealed interface TypeMismatchProblem {

        record UnreadableUuid() implements TypeMismatchProblem {
        }

        record BadFormat(String expectedType) implements TypeMismatchProblem {
        }

        static TypeMismatchProblem of(TypeMismatchException ex) {
            Class<?> requiredType = ex.getRequiredType();
            if (UUID.class.equals(requiredType)) {
                return new UnreadableUuid();
            }
            return new BadFormat(requiredType != null ? requiredType.getSimpleName() : "unknown");
        }
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {

        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .collect(Collectors.joining(", "));
        log.warn("Validation error: {} | body: {}", detail, ex.getBindingResult().getTarget());
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.BAD_REQUEST),
                VALIDATION_ERROR_CODE, detail), headers, request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {

        log.warn("Unreadable request body");
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.BAD_REQUEST),
                VALIDATION_ERROR_CODE, "Invalid request body"), headers, request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {

        log.debug("No handler found: {} {}", ex.getHttpMethod(), ex.getResourcePath());
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.NOT_FOUND),
                NOT_FOUND_CODE, NOT_FOUND_DETAIL), headers, request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public @Nullable ResponseEntity<Object> handleDataIntegrityViolation(
            DataIntegrityViolationException ex, WebRequest request) {

        ConstraintViolationKind outcome = ConstraintViolationClassifier.classify(ex);

        switch (outcome) {
            case UUID_COLLISION -> log.warn("UUID collision detected (race condition): {}", ex.getMessage());
            case DUPLICATE_ACTION -> log.warn("Duplicate action bypassed application check: {}", ex.getMessage());
            case UNEXPECTED_CONFLICT -> log.warn("Unexpected unique constraint violation: {}", ex.getMessage());
            case INVALID_DATA -> log.error("Database constraint violation", ex);
        }

        if (outcome.reportToSentry()) {
            Sentry.captureException(ex);
        }

        return respond(ex, Problems.fill(ProblemDetail.forStatus(outcome.status()),
                outcome.code(), outcome.clientMessage()), new HttpHeaders(), request);
    }

    @ExceptionHandler(CannotAcquireLockException.class)
    public @Nullable ResponseEntity<Object> handleCannotAcquireLock(CannotAcquireLockException ex, WebRequest request) {
        log.warn("Database deadlock detected: {}", ex.getMessage());
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE),
                DEADLOCK_CODE, DEADLOCK_DETAIL), new HttpHeaders(), request);
    }

    /**
     * When the DB is down, HikariCP cannot hand out a connection. Spring surfaces this as one of
     * two unrelated hierarchies depending on WHERE the connection was needed: a query that runs
     * outside a transaction yields DataAccessResourceFailureException (CannotGetJdbcConnectionException
     * is a subclass); a {@code @Transactional} method fails at transaction-begin and yields
     * CannotCreateTransactionException (a TransactionException, NOT a DataAccessException).
     */
    @ExceptionHandler({
            DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class
    })
    public @Nullable ResponseEntity<Object> handleDatabaseUnavailable(NestedRuntimeException ex, WebRequest request) {
        return switch (readUnavailableCause(ex)) {
            case ReadUnavailableCause.Found found -> handleErrorResponseException(
                    found.read(), found.read().getHeaders(), found.read().getStatusCode(), request);
            case ReadUnavailableCause.NotFound notFound -> {
                log.warn("Database unavailable (transient): {}", ex.getMessage());
                yield degraded(ex, DegradationErrorConstants.DB_UNAVAILABLE, request);
            }
        };
    }

    private sealed interface ReadUnavailableCause {

        record Found(ReadTemporarilyUnavailableException read) implements ReadUnavailableCause {
        }

        record NotFound() implements ReadUnavailableCause {
        }
    }

    private static ReadUnavailableCause readUnavailableCause(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable link = failure; link != null && visited.add(link); link = link.getCause()) {
            if (link instanceof ReadTemporarilyUnavailableException read) {
                return new ReadUnavailableCause.Found(read);
            }
        }
        return new ReadUnavailableCause.NotFound();
    }

    /**
     * When Redis is unreachable, Spring Data surfaces a RedisConnectionFailureException, a subclass
     * of DataAccessResourceFailureException; Spring dispatches it here by type specificity.
     */
    @ExceptionHandler(RedisConnectionFailureException.class)
    public @Nullable ResponseEntity<Object> handleRedisUnavailable(
            RedisConnectionFailureException ex, WebRequest request) {
        log.warn("Redis unavailable during authentication (transient): {}", ex.getMessage());
        return degraded(ex, DegradationErrorConstants.AUTH_UNAVAILABLE, request);
    }

    /**
     * The rate limiter uses a RAW Lettuce client (only {@code RedisConnectionConfig} does — bucket4j's
     * {@code LettuceBasedProxyManager} is handed a raw {@code RedisClient.connect(...)}), so a rate-limit
     * Redis outage does NOT surface as Spring Data's {@code RedisConnectionFailureException}. It rethrows
     * the raw {@code RedisException} (RedisConnectionException / RedisCommandTimeoutException /
     * RedisSystemException) unwrapped — or bucket4j's own {@code TimeoutException} when its request
     * timeout fires before Lettuce's equal command timeout.
     */
    @ExceptionHandler({RedisException.class, io.github.bucket4j.TimeoutException.class})
    public @Nullable ResponseEntity<Object> handleRateLimitRedisUnavailable(RuntimeException ex, WebRequest request) {
        log.warn("Rate-limit Redis unavailable (transient): {}", ex.getMessage());
        return degraded(ex, DegradationErrorConstants.RATE_LIMIT_UNAVAILABLE, request);
    }

    private @Nullable ResponseEntity<Object> degraded(
            Exception ex, DegradationErrorConstants.Entry entry, WebRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, DegradationErrorConstants.RETRY_AFTER_SECONDS);
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE),
                entry.code(), entry.message()), headers, request);
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public @Nullable ResponseEntity<Object> handleOptimisticLocking(
            ObjectOptimisticLockingFailureException ex, WebRequest request) {
        log.warn("Concurrent write conflict: {}", ex.getMessage());
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.CONFLICT),
                CONCURRENT_WRITE_CODE, CONCURRENT_WRITE_DETAIL), new HttpHeaders(), request);
    }

    @ExceptionHandler(IOException.class)
    public @Nullable ResponseEntity<Object> handleIOException(
            IOException ex, HttpServletResponse response, WebRequest request) {

        return switch (IoFailure.of(ex)) {
            case CLIENT_DISCONNECT -> {
                log.debug("SSE client disconnected ({}): {}", ex.getClass().getName(), ex.getMessage());
                yield null;
            }
            case UNEXPECTED -> {
                Sentry.captureException(ex);
                log.error("Unexpected IOException", ex);
                if (response.isCommitted()) {
                    yield null;
                }
                yield respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR),
                        INTERNAL_ERROR_CODE, INTERNAL_ERROR_DETAIL), new HttpHeaders(), request);
            }
        };
    }

    enum IoFailure {
        CLIENT_DISCONNECT,
        UNEXPECTED;

        static IoFailure of(IOException ex) {
            return ex instanceof ClientAbortException || carriesDisconnectStrerror(ex) ? CLIENT_DISCONNECT : UNEXPECTED;
        }
    }

    /**
     * Socket teardown reaches the JVM as a plain {@link IOException} carrying the OS strerror text
     * and nothing else — no subclass, no code — so these phrases are the only available signal.
     */
    private static final List<String> CLIENT_DISCONNECT_STRERRORS = List.of(
            "broken pipe",
            "connection reset",
            "connection abort",
            "stream closed");

    private static boolean carriesDisconnectStrerror(IOException ex) {
        String message = ex.getMessage() != null ? ex.getMessage().toLowerCase(Locale.ROOT) : "";
        return CLIENT_DISCONNECT_STRERRORS.stream().anyMatch(message::contains);
    }

    @ExceptionHandler(Exception.class)
    public @Nullable ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        Sentry.captureException(ex);
        log.error("Unexpected error", ex);
        return respond(ex, Problems.fill(ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR),
                INTERNAL_ERROR_CODE, INTERNAL_ERROR_DETAIL), new HttpHeaders(), request);
    }
}
