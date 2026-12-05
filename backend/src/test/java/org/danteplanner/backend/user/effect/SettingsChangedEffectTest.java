package org.danteplanner.backend.user.effect;

import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEventPayloadReader;
import org.danteplanner.backend.shared.outbox.service.EffectPushQueue;
import org.danteplanner.backend.shared.sse.ServerEventType;
import org.danteplanner.backend.shared.sse.SseChannel;
import org.danteplanner.backend.shared.sse.SseEnvelope;
import org.danteplanner.backend.shared.sse.SsePublisher;
import org.danteplanner.backend.support.RecordingSseChannelSender;
import org.danteplanner.backend.support.TestJsonMappers;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.WireTypes.server;

class SettingsChangedEffectTest {

    private final RecordingSseChannelSender sseChannel = new RecordingSseChannelSender();

    private final SsePublisher ssePublisher =
            new SsePublisher(sseChannel, TestJsonMappers.springDefaults(), new SimpleMeterRegistry());

    private final SettingsChangedEffect effect =
            new SettingsChangedEffect(new DomainEventPayloadReader(new ObjectMapper()));

    @Test
    void settingsArm_WhenApplied_EnqueuesOneInvalidationAndDeclaresNothing() {
        EffectPushQueue pushes = new EffectPushQueue(ssePublisher);

        FreshnessDeclarations.begin();
        try {
            effect.applyEffect(DomainEvent.of(DomainEventType.SETTINGS_CHANGED, UUID.randomUUID(), "{\"userId\": 7}"),
                    pushes);

            assertThat(FreshnessDeclarations.declaration().scopes()).isEmpty();
        } finally {
            FreshnessDeclarations.clear();
        }
        pushes.flush();

        assertThat(sseChannel.envelopes(SseChannel.USER)).containsExactly(
                new SseEnvelope.Wire(server(ServerEventType.SETTINGS_INVALIDATED), 7L, null, null, null, null, null));
    }

    @Test
    void type_WhenAsked_IsSettingsChanged() {
        assertThat(effect.type()).isEqualTo(DomainEventType.SETTINGS_CHANGED);
    }
}
