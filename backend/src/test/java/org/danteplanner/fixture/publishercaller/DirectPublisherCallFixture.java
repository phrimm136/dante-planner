package org.danteplanner.fixture.publishercaller;

import org.danteplanner.backend.shared.sse.SsePublisher;

public class DirectPublisherCallFixture {

    void announce(SsePublisher ssePublisher) {
        ssePublisher.publishSettingsInvalidation(1L);
    }
}
