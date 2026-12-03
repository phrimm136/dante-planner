package org.danteplanner.fixture.publishercaller;

import java.util.List;

import org.danteplanner.backend.shared.sse.SsePublisher;

public class PublisherMethodReferenceFixture {

    void announce(SsePublisher ssePublisher) {
        List.of(1L).forEach(ssePublisher::publishSettingsInvalidation);
    }
}
