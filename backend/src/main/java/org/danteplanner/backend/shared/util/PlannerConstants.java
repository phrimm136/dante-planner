package org.danteplanner.backend.shared.util;

public final class PlannerConstants {

    /**
     * Matches the width of the {@code planner_content.title} column.
     */
    public static final int TITLE_MAX_LENGTH = 255;

    public static final int BATCH_PULL_MAX_IDS = 50;

    /**
     * Matches the default of the {@code planner_content.title} column.
     */
    public static final String DEFAULT_TITLE = "Untitled";

    public static final boolean RETIRED_BOOKMARK_FLAG = false;

    public static final int TITLE_SEARCH_TOKEN_SIZE = 2;

    public static final int TITLE_SEARCH_PHRASE_MAX_CODE_POINTS = 129;

    public static final int CATALOG_QUERY_MAX_LENGTH = 200;

    private PlannerConstants() {
    }
}
