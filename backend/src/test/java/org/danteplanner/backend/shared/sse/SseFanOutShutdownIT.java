package org.danteplanner.backend.shared.sse;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.redis.testcontainers.RedisContainer;
import tools.jackson.databind.ObjectMapper;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.config.BoundedRedisConnections;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.TestJsonMappers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;

@Tag("containerized")
class SseFanOutShutdownIT {

    private static final long USER_WITHOUT_A_STREAM_HERE = 7L;
    private static final ObjectMapper OBJECT_MAPPER = TestJsonMappers.springDefaults().rebuild()
            .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    @Test
    void contextClose_WhenAFanOutHandlerIsInsideARepositoryCall_ClosesPersistenceOnlyAfterTheHandlerReturns()
            throws Exception {
        try (RedisContainer redis = new RedisContainer("redis:7-alpine")) {
            redis.start();
            AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
            context.registerBean("sseLocalRedisConnectionFactory", LettuceConnectionFactory.class,
                    () -> BoundedRedisConnections.connectionFactory(
                            new RedisStandaloneConfiguration(redis.getRedisHost(), redis.getRedisPort())));
            context.register(ProbeContext.class);
            context.refresh();
            HeldPreferences persistence = context.getBean(HeldPreferences.class);
            List<SimpleAsyncTaskExecutor> handlerExecutors =
                    List.copyOf(context.getBeansOfType(SimpleAsyncTaskExecutor.class).values());
            Hang.get(context.getBean(SseSubscription.class).connect(), "the SSE subscription");

            RedisClient publisherClient =
                    BoundedRedisConnections.redisClient(redis.getRedisHost(), redis.getRedisPort());
            try (StatefulRedisConnection<String, String> publisher = publisherClient.connect()) {
                publisher.sync().publish(SseChannel.USER.topic(), OBJECT_MAPPER.writeValueAsString(
                        new SseEnvelope.UserEvent(USER_WITHOUT_A_STREAM_HERE, SseEventType.NOTIFY_COMMENT, "n1",
                                Map.of("id", "n1"))));
                Hang.await(persistence.entered, "the fan-out handler entering the settings read");

                CompletableFuture<Void> closing = OwnThread.run(context::close);
                Hang.until(() -> persistence.closed
                                || handlerExecutors.stream().anyMatch(executor -> !executor.isActive()),
                        "the close reaching either the persistence layer or the fan-out handlers' executor");
                persistence.release.countDown();
                Hang.get(closing, "the context close");
            } finally {
                publisherClient.shutdown();
            }

            assertThat(persistence.violations).isEmpty();
            assertThat(persistence.closed).isTrue();
        }
    }

    @Configuration
    @Import(SseSubscriberConfig.class)
    static class ProbeContext {

        @Bean
        HeldPreferences heldPreferences() {
            return new HeldPreferences();
        }

        @Bean
        SseService sseService(HeldPreferences heldPreferences) {
            return new SseService(OBJECT_MAPPER, heldPreferences, userId -> "member",
                    presented -> StreamSessionProvider.StreamSessionOutcome.LIVE, new SyncTaskExecutor(),
                    new UniformStreamSpread(), Clock.systemUTC());
        }

        @Bean
        SseRedisSubscriber sseRedisSubscriber(SseService sseService) {
            return new SseRedisSubscriber(sseService, (event, clientPayload) -> { }, OBJECT_MAPPER);
        }
    }

    static final class HeldPreferences implements NotificationPreferenceProvider, AutoCloseable {

        private static final Preferences EVERY_NOTIFICATION = new Preferences(ON, ON, ON);

        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger inFlight = new AtomicInteger();
        private final List<String> violations = new CopyOnWriteArrayList<>();
        private volatile boolean closed;

        @Override
        public Preferences preferencesOf(Long userId) {
            if (closed) {
                violations.add("a settings read for user " + userId + " started after persistence closed");
            }
            inFlight.incrementAndGet();
            try {
                entered.countDown();
                Hang.await(release, "the test releasing the settings read");
                return EVERY_NOTIFICATION;
            } finally {
                inFlight.decrementAndGet();
            }
        }

        @Override
        public void close() {
            if (inFlight.get() > 0) {
                violations.add("persistence closed while " + inFlight.get() + " fan-out settings read(s) ran");
            }
            closed = true;
        }
    }
}
