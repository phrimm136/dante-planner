package org.danteplanner.backend.user.effect;

import lombok.RequiredArgsConstructor;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEffectHandler;
import org.danteplanner.backend.shared.outbox.service.DomainEventPayloadReader;
import org.danteplanner.backend.shared.outbox.service.EffectPushQueue;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SettingsChangedEffect implements DomainEffectHandler {

    private final DomainEventPayloadReader payloads;

    @Override
    public DomainEventType type() {
        return DomainEventType.SETTINGS_CHANGED;
    }

    @Override
    public void applyEffect(DomainEvent event, EffectPushQueue pushes) {
        pushes.settingsInvalidation(payloads.requireId(event, "userId"));
    }
}
