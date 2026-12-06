package org.danteplanner.backend.shared.redis;

import java.time.Duration;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.danteplanner.backend.shared.health.ProbeStreak;
import org.danteplanner.backend.shared.health.ReplyOutcome;

enum ProbePhase {

    STARTUP(RedisRoleProbe.Timeouts::startup, ProbeStreak::atStartup),
    RUNTIME(RedisRoleProbe.Timeouts::runtime, (streak, reply) -> streak.after(reply, streak.impliedState()));

    private final Function<RedisRoleProbe.Timeouts, Duration> timeout;
    private final BiFunction<ProbeStreak, ReplyOutcome, ProbeStreak.Step> decision;

    ProbePhase(Function<RedisRoleProbe.Timeouts, Duration> timeout,
            BiFunction<ProbeStreak, ReplyOutcome, ProbeStreak.Step> decision) {
        this.timeout = timeout;
        this.decision = decision;
    }

    Duration timeoutIn(RedisRoleProbe.Timeouts timeouts) {
        return timeout.apply(timeouts);
    }

    ProbeStreak.Step decide(ProbeStreak streak, ReplyOutcome reply) {
        return decision.apply(streak, reply);
    }
}
