package org.danteplanner.fixture.publishercaller;

import org.danteplanner.backend.shared.sse.SessionStreamEnder;
import org.danteplanner.backend.shared.sse.SseEnvelope;

public class DirectStreamEnderCallFixture {

    void end(SessionStreamEnder ender) {
        ender.endStreams(1L, new SseEnvelope.Scope.EveryDevice());
    }
}
