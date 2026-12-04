package org.danteplanner.backend.user.api;

import java.util.List;
import java.util.UUID;

public interface SessionEndHandler {

    sealed interface SessionToken {

        record Access(String token) implements SessionToken {
        }

        record Refresh(String token) implements SessionToken {
        }
    }

    void endSession(List<SessionToken> tokens, UUID deviceId);

    void endAllSessions(Long userId);
}
