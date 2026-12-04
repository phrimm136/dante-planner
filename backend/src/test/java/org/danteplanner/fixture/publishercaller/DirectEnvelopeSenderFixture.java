package org.danteplanner.fixture.publishercaller;

import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.danteplanner.backend.shared.sse.SseChannel;
import org.danteplanner.backend.shared.sse.SseChannelSender;
import org.danteplanner.backend.shared.sse.SseEnvelope;
import org.danteplanner.backend.shared.sse.SseEnvelopeSender;

public class DirectEnvelopeSenderFixture {

    void send(SseChannelSender channelSender) {
        new SseEnvelopeSender(channelSender, new ObjectMapper(), new SimpleMeterRegistry())
                .send(SseChannel.USER, new SseEnvelope.SettingsInvalidation(1L));
    }
}
