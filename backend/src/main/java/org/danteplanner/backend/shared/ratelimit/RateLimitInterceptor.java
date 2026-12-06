package org.danteplanner.backend.shared.ratelimit;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.benmanes.caffeine.cache.Ticker;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.config.DeviceIdResolver;
import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.config.LoginRedirect;
import org.danteplanner.backend.shared.config.SecurityProperties;
import org.danteplanner.backend.shared.exception.ProblemWriter;
import org.danteplanner.backend.shared.exception.Problems;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RoleGated;
import org.danteplanner.backend.shared.security.SpringContextAdapter;
import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.shared.util.ClientIpResolver;

/**
 * An interceptor runs inside the DispatcherServlet and therefore after the security filter chain,
 * where the authenticated principal is available.
 */
@Component
@Slf4j
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final String UNDECLARED_CODE = "RATE_LIMIT_UNDECLARED";
    private static final String CHARGE_SKIPPED_COUNTER = "rate_limit.charge_skipped";
    private static final String POLICY_TAG = "policy";
    private static final String BREAKER_OPEN = "Rate-limit store breaker open";

    private final RoleGated<RateLimitService> rateLimit;
    private final SecurityProperties securityProperties;
    private final DeviceIdResolver deviceIdResolver;
    private final FrontendProperties frontendProperties;
    private final ProblemWriter problemWriter;
    private final MeterRegistry meterRegistry;
    private final RefusedSubjects refusedSubjects;
    @MutableState
    private final AtomicBoolean storeUnavailable = new AtomicBoolean();

    public RateLimitInterceptor(
            RateLimitService rateLimitService,
            SecurityProperties securityProperties,
            DeviceIdResolver deviceIdResolver,
            FrontendProperties frontendProperties,
            ProblemWriter problemWriter,
            MeterRegistry meterRegistry,
            RedisRoleHealth roleHealth) {
        this.rateLimit = new RoleGated<>(RedisRole.RATE_LIMIT, rateLimitService, roleHealth, meterRegistry);
        this.securityProperties = securityProperties;
        this.deviceIdResolver = deviceIdResolver;
        this.frontendProperties = frontendProperties;
        this.problemWriter = problemWriter;
        this.meterRegistry = meterRegistry;
        this.refusedSubjects = new RefusedSubjects(meterRegistry, Ticker.systemTicker());
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {

        return switch (Declaration.of(handler, request.getDispatcherType())) {
            case Declaration.Declared declared -> charge(declared.annotation(), request, response);
            case Declaration.NotMetered notMetered -> true;
            case Declaration.Undeclared undeclared -> deny(undeclared.handlerMethod(), request, response);
        };
    }

    sealed interface Declaration {

        record Declared(RateLimited annotation) implements Declaration {
        }

        record NotMetered() implements Declaration {
        }

        record Undeclared(HandlerMethod handlerMethod) implements Declaration {
        }

        static Declaration of(Object handler, DispatcherType dispatcherType) {
            if (!(handler instanceof HandlerMethod handlerMethod)) {
                return new NotMetered();
            }
            // An SSE stream completing re-dispatches the same request through the same handler.
            if (dispatcherType != DispatcherType.REQUEST) {
                return new NotMetered();
            }
            RateLimited onMethod = handlerMethod.getMethodAnnotation(RateLimited.class);
            if (onMethod != null) {
                return new Declared(onMethod);
            }
            if (handlerMethod.hasMethodAnnotation(RateLimitExempt.class)) {
                return new NotMetered();
            }
            RateLimited onType = handlerMethod.getBeanType().getAnnotation(RateLimited.class);
            return onType == null ? new Undeclared(handlerMethod) : new Declared(onType);
        }
    }

    private boolean charge(RateLimited declaration, HttpServletRequest request, HttpServletResponse response) {
        RateLimitPolicy policy = declaration.value();
        Admission outage = Admission.ofOutage(policy.onStoreFailure(), declaration.denial());
        return rateLimit.call(service -> {
            try {
                return chargeBucket(service, declaration, request, response);
            } catch (RedisException | TimeoutException unavailable) {
                warnStoreUnavailable(outage, policy, unavailable);
                return withoutStore(outage, policy, response, () -> unavailable);
            }
        }, () -> withoutStore(outage, policy, response, () -> new RedisConnectionException(BREAKER_OPEN)));
    }

    private boolean redirectToLogin(HttpServletResponse response, String loginRedirect) {
        response.setStatus(HttpStatus.FOUND.value());
        response.setHeader(HttpHeaders.LOCATION, frontendProperties.getUrl() + loginRedirect);
        return false;
    }

    private boolean withoutStore(Admission outage, RateLimitPolicy policy, HttpServletResponse response,
            Supplier<RuntimeException> unavailable) {
        return switch (outage) {
            case REFUSE -> throw unavailable.get();
            case REDIRECT_LOGIN -> redirectToLogin(response, LoginRedirect.UNAVAILABLE);
            case ADMIT -> {
                meterRegistry.counter(CHARGE_SKIPPED_COUNTER, POLICY_TAG, policy.name()).increment();
                yield true;
            }
        };
    }

    private void warnStoreUnavailable(Admission outage, RateLimitPolicy policy, RuntimeException unavailable) {
        switch (outage) {
            case REFUSE -> { }
            case REDIRECT_LOGIN -> log.warn("Rate-limit store unavailable on a browser-navigation endpoint: {}",
                    unavailable.getMessage());
            case ADMIT -> warnUnmetered(policy, unavailable);
        }
    }

    private void warnUnmetered(RateLimitPolicy policy, RuntimeException unavailable) {
        switch (OutageSighting.of(storeUnavailable.compareAndSet(false, true))) {
            case FIRST -> log.warn("Rate-limit store unavailable, serving fail-open policies unmetered: {}",
                    unavailable.getMessage());
            case REPEATED -> log.debug("Rate-limit store still unavailable, {} charge skipped: {}",
                    policy, unavailable.getMessage());
        }
    }

    private enum Admission {
        ADMIT,
        REFUSE,
        REDIRECT_LOGIN;

        static Admission ofOutage(RateLimitPolicy.OnStoreFailure onStoreFailure, RateLimitDenial denial) {
            return switch (onStoreFailure) {
                case ADMIT -> ADMIT;
                case REFUSE -> refused(denial);
            };
        }

        static Admission refused(RateLimitDenial denial) {
            return switch (denial) {
                case RESPOND -> REFUSE;
                case REDIRECT_LOGIN -> REDIRECT_LOGIN;
            };
        }
    }

    private enum OutageSighting {
        FIRST,
        REPEATED;

        static OutageSighting of(boolean first) {
            return first ? FIRST : REPEATED;
        }
    }

    private void markStoreAvailable() {
        // Every request the bucket admits runs this on a flag all request threads share: reading first writes its cache line only when recovering from an outage.
        if (storeUnavailable.get()) {
            storeUnavailable.set(false);
        }
    }

    private boolean chargeBucket(RateLimitService service, RateLimited declaration, HttpServletRequest request,
            HttpServletResponse response) {
        RateLimitPolicy policy = declaration.value();
        ChargeKey key = switch (policy.subject()) {
            case CLIENT -> ChargeKey.Client.parse(policy, ClientIpResolver.resolveClientIdentifier(
                    request, securityProperties, () -> deviceIdResolver.resolve(request, response)));
            case USER -> ChargeKey.User.parse(policy, authenticatedUserId(), declaration.endpoint());
        };
        ConsumptionProbe probe = service.charge(policy, key);
        Admission admission = probe.isConsumed() ? Admission.ADMIT : Admission.refused(declaration.denial());
        return switch (admission) {
            case ADMIT -> {
                markStoreAvailable();
                yield true;
            }
            case REFUSE -> {
                refusedSubjects.record(key);
                throw refusalOf(key, probe);
            }
            case REDIRECT_LOGIN -> {
                refusedSubjects.record(key);
                RateLimitExceededException refusal = refusalOf(key, probe);
                log.warn("Rate limit exceeded on a browser-navigation endpoint: {}", refusal.getMessage());
                yield redirectToLogin(response, LoginRedirect.RATE_LIMITED);
            }
        };
    }

    private static RateLimitExceededException refusalOf(ChargeKey key, ConsumptionProbe probe) {
        long retryAfterSeconds = RateLimitService.retryAfterSeconds(probe.getNanosToWaitForRefill());
        return key.refusal(retryAfterSeconds);
    }

    private long authenticatedUserId() {
        return switch (SpringContextAdapter.viewer()) {
            case Viewer.Guest guest -> throw unauthenticatedCharge();
            case Viewer.Member member -> member.userId();
        };
    }

    private static IllegalStateException unauthenticatedCharge() {
        return new IllegalStateException(
                "A user-keyed rate-limit policy was charged without an authenticated principal");
    }

    private boolean deny(HandlerMethod handlerMethod, HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        String handlerName = handlerMethod.getBeanType().getName()
                + "." + handlerMethod.getMethod().getName();
        log.error("Denying request: handler {} declares no rate-limit policy", handlerName);

        problemWriter.write(request, response,
                Problems.fill(ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR),
                        UNDECLARED_CODE, "Request rejected"),
                new HttpHeaders());
        return false;
    }
}
