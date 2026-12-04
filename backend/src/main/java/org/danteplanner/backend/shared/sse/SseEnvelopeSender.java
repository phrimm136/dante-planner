package org.danteplanner.backend.shared.sse;

import java.util.function.Consumer;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.sentry.Sentry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;

@Slf4j
public final class SseEnvelopeSender {

    private static final String DROPPED_COUNTER = "sse.publish.dropped";

    private static final String UNSERIALIZABLE_COUNTER = "sse.publish.unserializable";

    private final SseChannelSender channelSender;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public SseEnvelopeSender(SseChannelSender channelSender, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.channelSender = channelSender;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    public void send(SseChannel channel, SseEnvelope envelope) {
        publish(channel, envelope, json -> channelSender.send(channel.topic(), json));
    }

    public void sendOnce(SseChannel channel, SseEnvelope envelope) {
        publish(channel, envelope, json -> channelSender.sendOnce(channel.topic(), json));
    }

    private void publish(SseChannel channel, SseEnvelope envelope, Consumer<String> transmit) {
        String json;
        try {
            json = objectMapper.writeValueAsString(envelope);
        } catch (JacksonException e) {
            meterRegistry.counter(UNSERIALIZABLE_COUNTER, "channel", channel.name()).increment();
            log.error("Failed to serialize SSE envelope for channel {} type {}", channel, envelope.typeValue(), e);
            Sentry.captureException(e);
            return;
        }

        try {
            transmit.accept(json);
        } catch (DataAccessException e) {
            meterRegistry.counter(DROPPED_COUNTER, "channel", channel.name()).increment();
            log.warn("SSE publish skipped, Redis unreachable (transient): channel {} type {}: {}",
                    channel, envelope.typeValue(), e.getMessage());
        }
    }
}
