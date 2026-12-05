package org.danteplanner.backend.support;

import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

public final class LockWaits {

    private static final String WAITING_ISOLATION_LEVELS = """
            SELECT t.trx_isolation_level FROM information_schema.innodb_trx t
            JOIN information_schema.processlist p ON p.id = t.trx_mysql_thread_id
            WHERE t.trx_state = 'LOCK WAIT' AND p.db = DATABASE()
            """;

    private static final String TAGGED_WAITER_IN_A_SNAPSHOT_TAKEN_DURING_THIS_POLL = """
            SELECT COUNT(*) FROM information_schema.innodb_trx w
            JOIN information_schema.innodb_trx h ON h.trx_mysql_thread_id = CONNECTION_ID()
            WHERE w.trx_state = 'LOCK WAIT' AND w.trx_query LIKE '%%/* %s */%%' AND h.trx_query LIKE '%%poll %s%%'
            """;

    private static final ThreadLocal<String> TAG = new ThreadLocal<>();

    private LockWaits() {
    }

    public static List<String> await(JdbcTemplate jdbc, int waiters, BooleanSupplier settled, String what) {
        AtomicReference<List<String>> waiting = new AtomicReference<>(List.of());
        Hang.until(() -> {
            waiting.set(jdbc.queryForList(WAITING_ISOLATION_LEVELS, String.class));
            return settled.getAsBoolean() || waiting.get().size() >= waiters;
        }, what);
        return waiting.get();
    }

    public static JdbcTemplate holding(Connection holder) {
        return new JdbcTemplate(new SingleConnectionDataSource(holder, true));
    }

    public static String tagged(String sql) {
        String tag = TAG.get();
        return tag == null ? sql : "/* " + tag + " */ " + sql;
    }

    public static <T> CompletableFuture<T> waiting(JdbcTemplate holder, Supplier<T> waiter, String what) {
        return waiting(holder, LockWaits::onItsOwnThread, waiter, what);
    }

    private static void onItsOwnThread(Runnable waiter) {
        Thread.ofPlatform().daemon().name("lock-waiter").start(waiter);
    }

    public static <T> CompletableFuture<T> waiting(JdbcTemplate holder, Executor executor, Supplier<T> waiter,
            String what) {
        String tag = "waiter " + UUID.randomUUID();
        CompletableFuture<T> started = CompletableFuture.supplyAsync(() -> {
            TAG.set(tag);
            try {
                return waiter.get();
            } finally {
                TAG.remove();
            }
        }, executor);
        Hang.until(() -> started.isDone() || holder.queryForObject(
                TAGGED_WAITER_IN_A_SNAPSHOT_TAKEN_DURING_THIS_POLL.formatted(tag, UUID.randomUUID()),
                Integer.class) > 0, what);
        return started;
    }

    public static <T> CompletableFuture<T> secondWaitsForFirst(TransactionTemplate readCommitted, JdbcTemplate jdbc,
            ExecutorService racer, Runnable first, Supplier<T> second, String what) {
        return secondWaitsForFirst(readCommitted, jdbc, racer, first, Supplier::get, second, what);
    }

    public static <T> CompletableFuture<T> secondWaitsForFirst(TransactionTemplate readCommitted, JdbcTemplate jdbc,
            ExecutorService racer, Runnable first, Function<Supplier<T>, T> secondsContext, Supplier<T> second,
            String what) {
        return readCommitted.execute(status -> {
            first.run();
            CompletableFuture<T> started = waiting(jdbc, racer,
                    () -> secondsContext.apply(() -> readCommitted.execute(other -> second.get())), what);
            assertThat(started).as(what).isNotDone();
            return started;
        });
    }
}
