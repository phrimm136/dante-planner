package org.danteplanner.backend.shared.sse;

import java.util.Map;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.resilience.annotation.EnableResilientMethods;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.sentry.Sentry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.support.TestJsonMappers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionStreamEnderTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    private final ObjectMapper objectMapper = TestJsonMappers.springDefaults();

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    @Configuration
    @EnableResilientMethods
    static class RetryHarness {

        @Bean
        SseChannelSender sseChannelSender(StringRedisTemplate stringRedisTemplate) {
            return new SseChannelSender(stringRedisTemplate);
        }
    }

    private AnnotationConfigApplicationContext retryHarness() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(StringRedisTemplate.class, () -> stringRedisTemplate);
        context.register(RetryHarness.class);
        context.refresh();
        return context;
    }

    @Test
    void endStreams_WhenEverySendFails_TriesOnceAndCountsTheDrop() {
        when(stringRedisTemplate.convertAndSend(anyString(), any()))
                .thenThrow(new RedisConnectionFailureException("primary unreachable"));

        try (AnnotationConfigApplicationContext context = retryHarness()) {
            SessionStreamEnder ender = new SessionStreamEnder(
                    context.getBean(SseChannelSender.class), objectMapper, meterRegistry);

            assertThatCode(() -> ender.endStreams(7L, new SseEnvelope.Scope.EveryDevice()))
                    .doesNotThrowAnyException();
        }

        verify(stringRedisTemplate, times(1)).convertAndSend(eq("sse:user"), anyString());
        assertThat(meterRegistry.get("sse.publish.dropped").tag("channel", "USER").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void publishUserEvent_WhenEverySendFails_SpendsEveryRetriedAttempt() {
        when(stringRedisTemplate.convertAndSend(anyString(), any()))
                .thenThrow(new RedisConnectionFailureException("primary unreachable"));

        try (AnnotationConfigApplicationContext context = retryHarness()) {
            SsePublisher publisher = new SsePublisher(
                    context.getBean(SseChannelSender.class), objectMapper, meterRegistry);

            publisher.publishUserEvent(7L, SseEventType.NOTIFY_COMMENT, "n1", Map.of());
        }

        verify(stringRedisTemplate, times(SseConstants.PUBLISH_MAX_ATTEMPTS))
                .convertAndSend(eq("sse:user"), anyString());
    }

    @Test
    void endStreams_WhenTheSendFailsUnexpectedly_CountsItAndReportsItToSentry() {
        IllegalStateException failure =
                new IllegalStateException(new RedisConnectionFailureException("primary unreachable"));
        when(stringRedisTemplate.convertAndSend(anyString(), any())).thenThrow(failure);
        SessionStreamEnder ender = new SessionStreamEnder(
                new SseChannelSender(stringRedisTemplate), objectMapper, meterRegistry);

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            assertThatCode(() -> ender.endStreams(7L, new SseEnvelope.Scope.EveryDevice()))
                    .doesNotThrowAnyException();

            sentry.verify(() -> Sentry.captureException(same(failure)));
        }
        assertThat(meterRegistry.get("sse.publish.session_end_failed").counter().count()).isEqualTo(1.0);
    }

    @Test
    void endStreams_WhenTheSendSucceeds_CountsAndReportsNothing() {
        SessionStreamEnder ender = new SessionStreamEnder(
                new SseChannelSender(stringRedisTemplate), objectMapper, meterRegistry);

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            ender.endStreams(7L, new SseEnvelope.Scope.EveryDevice());

            sentry.verify(() -> Sentry.captureException(any(Throwable.class)), never());
        }
        verify(stringRedisTemplate).convertAndSend(eq("sse:user"), anyString());
        assertThat(meterRegistry.find("sse.publish.session_end_failed").counter()).isNull();
    }
}
