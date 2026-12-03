package org.danteplanner.backend.integration;

final class JdbcUrls {

    private JdbcUrls() {
    }

    /** Appends the driver flag, respecting any query string the container url already carries. */
    static String withSessionStateTracking(String jdbcUrl) {
        return jdbcUrl + (jdbcUrl.contains("?") ? "&" : "?") + "trackSessionState=true";
    }
}
