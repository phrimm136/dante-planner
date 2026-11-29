package org.danteplanner.backend.shared.sse;

public interface StreamAccountProvider {

    String accountOf(Long userId);
}
