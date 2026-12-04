package org.danteplanner.backend.moderation.dto;

import org.jspecify.annotations.Nullable;

import org.danteplanner.backend.moderation.api.Listing;
import org.danteplanner.backend.moderation.api.ModeratedPlanner;
import org.danteplanner.backend.shared.failure.Option;

import java.time.Instant;
import java.util.UUID;

public record ModerationResponse(
    UUID plannerId,
    String title,
    boolean hiddenFromRecommended,
    @Nullable Long hiddenByModeratorId,
    @Nullable String hiddenReason,
    @Nullable Instant hiddenAt,
    int upvotes
) {

    public static ModerationResponse from(ModeratedPlanner planner, int upvotes) {
        return switch (planner.listing()) {
            case Listing.Listed listed ->
                    new ModerationResponse(planner.id(), planner.title(), false, null, null, null, upvotes);
            case Listing.Hidden(Option.Some<Long>(Long by), String reason, Instant at) ->
                    new ModerationResponse(planner.id(), planner.title(), true, by, reason, at, upvotes);
            case Listing.Hidden(Option.None<Long>(), String reason, Instant at) ->
                    new ModerationResponse(planner.id(), planner.title(), true, null, reason, at, upvotes);
        };
    }
}
