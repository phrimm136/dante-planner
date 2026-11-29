package org.danteplanner.backend.shared.redis;

import java.util.EnumMap;
import java.util.Map;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

public final class RedisRoleHealth {

    private final CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
    private final Map<RedisRole, CircuitBreaker> breakers;

    public RedisRoleHealth() {
        Map<RedisRole, CircuitBreaker> byRole = new EnumMap<>(RedisRole.class);
        for (RedisRole role : RedisRole.values()) {
            byRole.put(role, registry.circuitBreaker(role.breakerName()));
        }
        this.breakers = Map.copyOf(byRole);
    }

    public boolean isAvailable(RedisRole role) {
        return breaker(role).getState() == CircuitBreaker.State.CLOSED;
    }

    CircuitBreaker breaker(RedisRole role) {
        CircuitBreaker breaker = breakers.get(role);
        if (breaker == null) {
            throw new IllegalStateException("no breaker registered for Redis role " + role);
        }
        return breaker;
    }

    CircuitBreakerRegistry registry() {
        return registry;
    }
}
