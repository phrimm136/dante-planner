package org.danteplanner.backend.integration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Repository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.hibernate.engine.jdbc.spi.SQLExceptionLogging;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.comment.exception.CommentNotFoundException;
import org.danteplanner.backend.shared.config.ChosenReadSource;
import org.danteplanner.backend.shared.config.ReadSourceSelector;
import org.danteplanner.backend.shared.freshness.ScopedRead;
import org.danteplanner.backend.support.LogCapture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(SchemaChangeRetryIT.Probes.class)
class SchemaChangeRetryIT extends SharedRoutingSupport {

    private static final String OPENED = "ddl_retry.opened";
    private static final String ALTERED = "ddl_retry.altered";
    private static final String MISSING = "ddl_retry.missing";
    private static final String REBUILD_ALTERED = "ALTER TABLE " + ALTERED + " FORCE";
    private static final int TABLE_DEFINITION_CHANGED = 1412;
    private static final String RETRIES = "read.schema_change.retries";
    private static final String OUTCOME = "outcome";
    private static final String ANSWERED = "answered";
    private static final String FAILED = "failed";
    private static final String SEOUL_REPLICA = "seoul-replica";
    private static final String PRIMARY = "primary";
    private static final String NO_SOURCE = "none";
    private static final String HELD_LOCK = "schemaChangeRetryIT";

    @Autowired
    private SnapshotReads reads;

    @Autowired
    private WriteAroundRead writes;

    @Autowired
    private LockedReads lockedReads;

    @Autowired
    private ReadSourceSelector selector;

    @Autowired
    private MeterRegistry meterRegistry;

    private final AtomicInteger attempts = new AtomicInteger();
    private final List<String> sources = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        replicaBreaker().reset();
        attempts.set(0);
        sources.clear();
        sql("CREATE DATABASE IF NOT EXISTS ddl_retry",
                "CREATE TABLE IF NOT EXISTS " + OPENED + " (id BIGINT AUTO_INCREMENT PRIMARY KEY)",
                "CREATE TABLE IF NOT EXISTS " + ALTERED + " (id BIGINT AUTO_INCREMENT PRIMARY KEY)");
    }

    @Test
    void read_WhenATableItTouchesIsAlteredAfterItsSnapshot_AnswersOnASecondTransactionAndCountsIt() {
        double answeredBefore = retries(ANSWERED);

        ScopedRead<Long> read;
        List<ILoggingEvent> driverErrorLines;
        try (LogCapture capture = LogCapture.onThisThreadNamed(SQLExceptionLogging.ERROR_NAME)) {
            read = reads.countAcross(ALTERED, alterOnFirstAttempt());
            driverErrorLines = capture.events();
        }

        assertThat(read.value()).isZero();
        assertThat(attempts).hasValue(2);
        assertThat(retries(ANSWERED) - answeredBefore).isEqualTo(1.0);
        assertThat(driverErrorLines).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains(String.valueOf(TABLE_DEFINITION_CHANGED)));
        assertThat(driverErrorLines).extracting(ILoggingEvent::getLevel).containsOnly(Level.WARN);
    }

    @Test
    void read_WhenTheRetryMeetsTheSchemaChangeAgain_SurfacesTheErrorAfterOneRetry() {
        double failedBefore = retries(FAILED);

        assertThatThrownBy(() -> reads.countAcross(ALTERED, alterOnEveryAttempt()))
                .isInstanceOf(JpaSystemException.class)
                .rootCause()
                .isInstanceOfSatisfying(SQLException.class,
                        cause -> assertThat(cause.getErrorCode()).isEqualTo(TABLE_DEFINITION_CHANGED));
        assertThat(attempts).hasValue(2);
        assertThat(retries(FAILED) - failedBefore).isEqualTo(1.0);
    }

    @Test
    void write_WhenATableItTouchesIsAlteredAfterItsSnapshot_SurfacesTheErrorWithoutARetry() {
        double answeredBefore = retries(ANSWERED);
        long openedBefore = countOf(OPENED);

        assertThatThrownBy(() -> writes.insertThenCount(alterOnFirstAttempt()))
                .isInstanceOf(JpaSystemException.class)
                .rootCause()
                .isInstanceOfSatisfying(SQLException.class,
                        cause -> assertThat(cause.getErrorCode()).isEqualTo(TABLE_DEFINITION_CHANGED));
        assertThat(attempts).hasValue(1);
        assertThat(countOf(OPENED)).isEqualTo(openedBefore);
        assertThat(retries(ANSWERED)).isEqualTo(answeredBefore);
    }

    @Test
    void read_WhenItJoinsAnOuterWriteThatMeetsTheSchemaChange_IsNotRetriedOnItsOwn() {
        long openedBefore = countOf(OPENED);

        assertThatThrownBy(() -> writes.insertThenRead(alterOnFirstAttempt()))
                .isInstanceOf(JpaSystemException.class)
                .rootCause()
                .isInstanceOfSatisfying(SQLException.class,
                        cause -> assertThat(cause.getErrorCode()).isEqualTo(TABLE_DEFINITION_CHANGED));
        assertThat(attempts).hasValue(1);
        assertThat(countOf(OPENED)).isEqualTo(openedBefore);
    }

    @Test
    void read_WhenItFailsWithADomainException_IsNotRetried() {
        assertThatThrownBy(() -> reads.countAcross(ALTERED, () -> {
            attempts.incrementAndGet();
            throw new CommentNotFoundException(0L);
        })).isInstanceOf(CommentNotFoundException.class)
                .hasMessage("Comment not found with id: 0");
        assertThat(attempts).hasValue(1);
    }

    @Test
    void read_WhenItFailsWithAnotherSqlError_IsNotRetried() {
        assertThatThrownBy(() -> reads.countAcross(MISSING, attempts::incrementAndGet))
                .rootCause()
                .isInstanceOfSatisfying(SQLException.class,
                        cause -> assertThat(cause.getErrorCode()).isNotEqualTo(TABLE_DEFINITION_CHANGED));
        assertThat(attempts).hasValue(1);
    }

    @Test
    void read_WhenRoutedToTheReplica_IsRetriedOnTheReplica() {
        reads.countAcross(ALTERED, alterOnFirstAttempt());

        assertThat(sources).containsExactly(SEOUL_REPLICA, SEOUL_REPLICA);
    }

    @Test
    void read_WhenRoutedToThePrimary_IsRetriedOnThePrimary() {
        replicaBreaker().transitionToForcedOpenState();
        try {
            reads.countAcross(ALTERED, alterOnFirstAttempt());
        } finally {
            replicaBreaker().reset();
        }

        assertThat(sources).containsExactly(PRIMARY, PRIMARY);
    }

    @Test
    void read_WhenTheReplicaLeavesRotationBetweenAttempts_RetriesWhereRoutingChoosesAgain() {
        try {
            reads.countAcross(ALTERED, () -> {
                if (attempt() == 1) {
                    replicaBreaker().transitionToForcedOpenState();
                    sql(REBUILD_ALTERED);
                }
            });
        } finally {
            replicaBreaker().reset();
        }

        assertThat(sources).containsExactly(SEOUL_REPLICA, PRIMARY);
    }

    @Test
    void read_WhenReadCommitted_SeesTheAlteredTableWithoutARetry() {
        double answeredBefore = retries(ANSWERED);

        ScopedRead<Long> read = reads.countAcrossReadCommitted(ALTERED, alterOnFirstAttempt());

        assertThat(read.value()).isZero();
        assertThat(attempts).hasValue(1);
        assertThat(retries(ANSWERED)).isEqualTo(answeredBefore);
    }

    @Test
    void scheduledRead_WhenItsSnapshotMeetsASchemaChange_RunsTwiceUnderTheOneLockItHolds() {
        Long answer = lockedReads.countUnderLock(alterOnFirstAttempt());
        Long whileLockIsHeld = lockedReads.countUnderLock(alterOnFirstAttempt());

        assertThat(answer).isZero();
        assertThat(attempts).hasValue(2);
        assertThat(whileLockIsHeld).isNull();
    }

    private Runnable alterOnFirstAttempt() {
        return () -> {
            if (attempt() == 1) {
                sql(REBUILD_ALTERED);
            }
        };
    }

    private Runnable alterOnEveryAttempt() {
        return () -> {
            attempt();
            sql(REBUILD_ALTERED);
        };
    }

    private int attempt() {
        sources.add(ChosenReadSource.source().fold(ReadSourceSelector.Source::name, () -> NO_SOURCE));
        return attempts.incrementAndGet();
    }

    private double retries(String outcome) {
        Counter counter = meterRegistry.find(RETRIES).tag(OUTCOME, outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private CircuitBreaker replicaBreaker() {
        return selector.sources().stream()
                .filter(source -> source.name().equals(SEOUL_REPLICA))
                .findFirst()
                .orElseThrow()
                .breaker();
    }

    private static long countOf(String table) {
        try (Connection connection = connect();
                Statement statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException("could not count " + table, e);
        }
    }

    private static void sql(String... statements) {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not run " + List.of(statements), e);
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }

    @TestConfiguration
    static class Probes {

        @Bean
        SnapshotReads snapshotReads() {
            return new SnapshotReads();
        }

        @Bean
        WriteAroundRead writeAroundRead(SnapshotReads reads) {
            return new WriteAroundRead(reads);
        }

        @Bean
        LockedReads lockedReads() {
            return new LockedReads();
        }
    }

    @Repository
    static class LockedReads {

        @PersistenceContext
        private EntityManager entityManager;

        @SchedulerLock(name = HELD_LOCK, lockAtLeastFor = "PT30S")
        @Transactional(readOnly = true)
        public Long countUnderLock(Runnable betweenTables) {
            return countAcrossTables(entityManager, ALTERED, betweenTables);
        }
    }

    @Repository
    static class SnapshotReads {

        @PersistenceContext
        private EntityManager entityManager;

        @Transactional(readOnly = true)
        public ScopedRead<Long> countAcross(String table, Runnable betweenTables) {
            return new ScopedRead<>(countAcrossTables(entityManager, table, betweenTables), Set.of());
        }

        @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
        public ScopedRead<Long> countAcrossReadCommitted(String table, Runnable betweenTables) {
            return new ScopedRead<>(countAcrossTables(entityManager, table, betweenTables), Set.of());
        }
    }

    @Repository
    static class WriteAroundRead {

        private final SnapshotReads reads;

        @PersistenceContext
        private EntityManager entityManager;

        WriteAroundRead(SnapshotReads reads) {
            this.reads = reads;
        }

        @Transactional
        public long insertThenCount(Runnable betweenTables) {
            count(entityManager, OPENED);
            entityManager.createNativeQuery("INSERT INTO " + OPENED + " () VALUES ()").executeUpdate();
            betweenTables.run();
            return count(entityManager, ALTERED);
        }

        @Transactional
        public long insertThenRead(Runnable betweenTables) {
            count(entityManager, OPENED);
            entityManager.createNativeQuery("INSERT INTO " + OPENED + " () VALUES ()").executeUpdate();
            return reads.countAcross(ALTERED, betweenTables).value();
        }
    }

    private static long countAcrossTables(EntityManager entityManager, String table, Runnable betweenTables) {
        count(entityManager, OPENED);
        betweenTables.run();
        return count(entityManager, table);
    }

    private static long count(EntityManager entityManager, String table) {
        return ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM " + table).getSingleResult())
                .longValue();
    }
}
