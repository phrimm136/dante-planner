package org.danteplanner.backend.shared.security;

public enum ReadBoundary {
    OPENS_READ,
    JOINS_OR_WRITES;

    static ReadBoundary of(boolean readOnly, boolean transactionActive) {
        return readOnly && !transactionActive ? OPENS_READ : JOINS_OR_WRITES;
    }
}
