package org.danteplanner.backend.shared.config;

import java.util.List;

enum PoolOwner {
    PRIMARY_POOL,
    OWN_POOL,
    UNNAMED;

    static PoolOwner of(ReadSourceProperties.Source source, List<ReadSourceProperties.Source> sources) {
        if (source.name().isBlank()) {
            return UNNAMED;
        }
        return source.isPrimary() && sources.get(0).equals(source) ? PRIMARY_POOL : OWN_POOL;
    }
}
