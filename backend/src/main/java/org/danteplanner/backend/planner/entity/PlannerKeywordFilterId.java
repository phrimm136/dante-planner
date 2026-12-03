package org.danteplanner.backend.planner.entity;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

public record PlannerKeywordFilterId(String keyword, Instant firstPublishedAt, UUID plannerId) implements Serializable {
}
