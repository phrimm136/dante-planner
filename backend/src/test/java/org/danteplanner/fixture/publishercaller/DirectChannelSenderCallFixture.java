package org.danteplanner.fixture.publishercaller;

import org.danteplanner.backend.shared.sse.SseChannelSender;

public class DirectChannelSenderCallFixture {

    void send(SseChannelSender sender) {
        sender.send("sse:user", "{}");
    }
}
