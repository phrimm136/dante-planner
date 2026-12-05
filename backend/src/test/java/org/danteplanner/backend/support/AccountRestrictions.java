package org.danteplanner.backend.support;

import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcOperations;

import org.danteplanner.backend.user.entity.User;
import org.jspecify.annotations.Nullable;

public final class AccountRestrictions {

    private AccountRestrictions() {
    }

    public static void ban(JdbcOperations jdbc, User user, Instant at, @Nullable Long by) {
        jdbc.update("UPDATE users SET banned_at = ?, banned_by = ?, updated_at = ? WHERE id = ?",
                Timestamp.from(at), by, Timestamp.from(at), user.getId());
    }

    public static void timeOut(JdbcOperations jdbc, User user, Instant until) {
        jdbc.update("UPDATE users SET timeout_until = ? WHERE id = ?", Timestamp.from(until), user.getId());
    }

    public static void clearTimeout(JdbcOperations jdbc, User user) {
        jdbc.update("UPDATE users SET timeout_until = NULL WHERE id = ?", user.getId());
    }
}
