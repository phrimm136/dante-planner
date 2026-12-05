package org.danteplanner.backend.shared.config;

import org.springframework.transaction.annotation.Transactional;

import org.danteplanner.backend.shared.security.SpringContextAdapter;

public enum ReadBoundary {
    OPENS_READ,
    JOINS_OR_WRITES;

    public static ReadBoundary current(Transactional transactional) {
        return of(transactional.readOnly(), SpringContextAdapter.transactionActive());
    }

    static ReadBoundary of(boolean readOnly, boolean transactionActive) {
        return readOnly && !transactionActive ? OPENS_READ : JOINS_OR_WRITES;
    }
}
