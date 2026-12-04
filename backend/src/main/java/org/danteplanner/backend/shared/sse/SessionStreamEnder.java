package org.danteplanner.backend.shared.sse;

import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.sentry.Sentry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class SessionStreamEnder {

    private static final String FAILED_COUNTER = "sse.publish.session_end_failed";

    private final SseEnvelopeSender sender;
    private final MeterRegistry meterRegistry;

    public SessionStreamEnder(SseChannelSender channelSender, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.sender = new SseEnvelopeSender(channelSender, objectMapper, meterRegistry);
        this.meterRegistry = meterRegistry;
    }

    public void endStreams(Long userId, SseEnvelope.Scope scope) {
        try {
            sender.sendOnce(SseChannel.USER, new SseEnvelope.SessionEnded(userId, scope));
        } catch (RuntimeException e) {
            meterRegistry.counter(FAILED_COUNTER).increment();
            log.error("Ending the streams of user {} failed; the revocation stands", userId, e);
            Sentry.captureException(e);
        }
    }
}
