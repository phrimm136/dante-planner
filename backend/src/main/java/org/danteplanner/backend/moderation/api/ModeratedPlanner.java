package org.danteplanner.backend.moderation.api;

import java.util.UUID;

public record ModeratedPlanner(UUID id, String title, Listing listing) {}
