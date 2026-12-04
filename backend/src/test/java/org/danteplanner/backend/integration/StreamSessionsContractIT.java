package org.danteplanner.backend.integration;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;

import org.danteplanner.backend.auth.token.RefreshRotationService;
import org.danteplanner.backend.auth.token.TokenBlacklistService;
import org.danteplanner.backend.support.AuthReads;
import org.danteplanner.backend.support.IssuedTokenStreamSessions;
import org.danteplanner.backend.support.RecordingRefreshRotation;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.TestJwt;

@Tag("containerized")
class StreamSessionsContractIT extends IssuedTokenStreamSessions {

    private static StringRedisTemplate authRedis;

    StreamSessionsContractIT() {
        super(overRedis());
    }

    private static Tokens overRedis() {
        TestJwt jwt = new TestJwt();
        return new Tokens(jwt,
                new TokenBlacklistService(AuthReads.writesTo(authRedis), AuthReads.from(authRedis),
                        new SimpleMeterRegistry(), jwt.clock(), jwt.properties().getRefreshTokenExpiry()),
                new RefreshRotationService(AuthReads.writesTo(authRedis), jwt.service(), jwt.service(),
                        jwt.properties(), new SimpleMeterRegistry(), jwt.clock(),
                        RecordingRefreshRotation.DEFAULT_RETRY_REUSE_WINDOW_MS));
    }

    @BeforeAll
    static void connect() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(
                SharedRedisContainerSupport.host(), SharedRedisContainerSupport.port()));
        factory.afterPropertiesSet();
        authRedis = new StringRedisTemplate(factory);
        authRedis.afterPropertiesSet();
    }

    @AfterAll
    static void disconnect() {
        ((LettuceConnectionFactory) authRedis.getRequiredConnectionFactory()).destroy();
    }

    @Override
    public Long freshUserId() {
        return TestDataFactory.nextUserId();
    }
}
