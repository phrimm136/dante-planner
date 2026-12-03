package org.danteplanner.backend.planner.repository;

import java.util.List;
import java.util.UUID;

public interface PlannerCatalogPages {

    List<UUID> pageIds(CatalogPageSql sql);

    long totalOf(CatalogPageSql sql);
}
