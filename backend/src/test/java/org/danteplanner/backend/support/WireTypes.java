package org.danteplanner.backend.support;

import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.sse.ServerEventType;
import org.danteplanner.backend.shared.sse.SseEnvelope.WireType;

public final class WireTypes {

    private WireTypes() {
    }

    public static WireType client(SseEventType type) {
        return new WireType.Client(type);
    }

    public static WireType server(ServerEventType type) {
        return new WireType.Server(type);
    }
}
