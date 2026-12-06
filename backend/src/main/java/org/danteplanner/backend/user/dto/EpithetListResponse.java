package org.danteplanner.backend.user.dto;

import java.util.List;

public record EpithetListResponse(
    List<String> epithets
) {

    public EpithetListResponse {
        epithets = List.copyOf(epithets);
    }
}
