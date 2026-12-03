package org.danteplanner.backend.integration;

import java.lang.ref.Reference;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.sql.DataSource;

import org.danteplanner.backend.shared.gtid.GtidCapturingDataSource;
import org.danteplanner.backend.shared.gtid.GtidWriteCapture;
import org.danteplanner.backend.shared.gtid.TrackedPrimary;
import org.danteplanner.backend.shared.gtid.TrackingFacts;
import org.danteplanner.backend.support.Garbage;
import org.danteplanner.backend.support.Hang;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.zaxxer.hikari.HikariDataSource;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("containerized")
@ResourceLock(CausalHarnessSupport.SHARED_HARNESS)
class GtidCaptureSourceIT {

    private static final String OWN_GTID_SET = "^[0-9a-f-]{36}:(\\d+)-\\1$";
    private static final String INSERT = "INSERT INTO capture_probe () VALUES ()";

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final GtidWriteCapture capture = new GtidWriteCapture(meters);

    @BeforeEach
    void createTable() throws SQLException {
        execute("CREATE TABLE capture_probe (id INT PRIMARY KEY AUTO_INCREMENT)");
        capture.begin();
    }

    @AfterEach
    void dropTable() throws SQLException {
        capture.clear();
        execute("DROP TABLE capture_probe");
    }

    @Test
    void commit_WhenDriverAndServerTrack_CapturesTheTransactionsOwnGtid() throws SQLException {
        commit(capturing(driver(trackingUrl())), INSERT);

        assertThat(capture.takeCapture()).isInstanceOfSatisfying(GtidWriteCapture.CaptureOutcome.Taken.class,
                taken -> assertThat(taken.gtidSet()).matches(OWN_GTID_SET));
    }

    @Test
    void commit_WhenDriverAndServerTrackAndNothingIsWritten_CapturesNothing() throws SQLException {
        commit(capturing(driver(trackingUrl())), "SELECT 1");

        assertThat(capture.takeCapture()).isInstanceOf(GtidWriteCapture.CaptureOutcome.NothingCaptured.class);
    }

    @Test
    void autocommitWrite_WhenAWindowIsOpen_IsCaptured() throws SQLException {
        try (Connection connection = capturing(driver(trackingUrl())).getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(INSERT);
        }

        assertThat(capture.takeCapture()).isInstanceOfSatisfying(GtidWriteCapture.CaptureOutcome.Taken.class,
                taken -> assertThat(taken.gtidSet()).matches(OWN_GTID_SET));
    }

    @Test
    void commit_WhenAStatementFollowsOnTheSameConnection_KeepsTheCapture() throws SQLException {
        try (Connection connection = capturing(driver(trackingUrl())).getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(INSERT);
            }
            connection.commit();
            connection.setAutoCommit(true);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT 1");
            }
        }

        assertThat(capture.takeCapture()).isInstanceOfSatisfying(GtidWriteCapture.CaptureOutcome.Taken.class,
                taken -> assertThat(taken.gtidSet()).matches(OWN_GTID_SET));
    }

    @Test
    void commit_WhenTheConnectionWasLentTwiceBefore_DeliversTheGtidOnce() throws SQLException {
        try (HikariDataSource pool = singleConnectionPool()) {
            GtidCapturingDataSource dataSource = capturing(pool);
            dataSource.getConnection().close();
            dataSource.getConnection().close();

            commit(dataSource, INSERT);
        }

        assertThat(meters.counter("gtid.capture").count()).isEqualTo(1.0);
        assertThat(capture.takeCapture()).isInstanceOfSatisfying(GtidWriteCapture.CaptureOutcome.Taken.class,
                taken -> assertThat(taken.gtidSet()).matches(OWN_GTID_SET));
    }

    @Test
    void commit_WhenGarbageIsCollectedDuringTheLease_IsCaptured() throws SQLException {
        try (HikariDataSource pool = singleConnectionPool()) {
            GtidCapturingDataSource dataSource = capturing(pool);
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                Garbage.collect();
                try (Statement statement = connection.createStatement()) {
                    statement.execute(INSERT);
                }
                connection.commit();
            }
            Reference.reachabilityFence(dataSource);
        }

        assertThat(capture.takeCapture()).isInstanceOf(GtidWriteCapture.CaptureOutcome.Taken.class);
    }

    @Test
    void commit_WhenAnotherThreadCommits_IsCapturedOnlyOnThatThread() throws SQLException, ExecutionException {
        GtidCapturingDataSource dataSource = capturing(driver(trackingUrl()));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            GtidWriteCapture.CaptureOutcome workerOutcome = Hang.get(worker.submit(() -> {
                capture.begin();
                try {
                    commit(dataSource, INSERT);
                    return capture.takeCapture();
                } finally {
                    capture.clear();
                }
            }), "the worker thread committing one row");

            assertThat(workerOutcome).isInstanceOf(GtidWriteCapture.CaptureOutcome.Taken.class);
            assertThat(capture.takeCapture()).isInstanceOf(GtidWriteCapture.CaptureOutcome.NothingCaptured.class);
        } finally {
            worker.shutdown();
        }
    }

    @Test
    void trackingFacts_WhenTheJdbcUrlDoesNotTrackSessionState_AreRefused() throws SQLException {
        DriverManagerDataSource pool = driver(CausalHarnessSupport.PRIMARY.getJdbcUrl());

        TrackingFacts facts = TrackingFacts.read(pool);

        assertThat(facts).isEqualTo(new TrackingFacts("OWN_GTID", false));
        assertThatThrownBy(() -> TrackedPrimary.parse(facts, pool))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith(TrackedPrimary.UNTRACKED_MESSAGE);
    }

    @Test
    void commit_WhenTheTrackerIsOffAfterBoot_CapturesNothingAndThrowsNothing() {
        GtidCapturingDataSource dataSource = capturing(driver(CausalHarnessSupport.PRIMARY.getJdbcUrl()));

        assertThatCode(() -> commit(dataSource, INSERT)).doesNotThrowAnyException();
        assertThat(capture.takeCapture()).isInstanceOf(GtidWriteCapture.CaptureOutcome.NothingCaptured.class);
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = driver(CausalHarnessSupport.PRIMARY.getJdbcUrl()).getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void commit(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            connection.commit();
        }
    }

    private GtidCapturingDataSource capturing(DataSource pool) {
        return new GtidCapturingDataSource(TrackedPrimary.parse(new TrackingFacts("OWN_GTID", true), pool), capture);
    }

    private static HikariDataSource singleConnectionPool() {
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl(trackingUrl());
        pool.setUsername(CausalHarnessSupport.PRIMARY.getUsername());
        pool.setPassword(CausalHarnessSupport.PRIMARY.getPassword());
        pool.setMaximumPoolSize(1);
        return pool;
    }

    private static String trackingUrl() {
        return JdbcUrls.withSessionStateTracking(CausalHarnessSupport.PRIMARY.getJdbcUrl());
    }

    private static DriverManagerDataSource driver(String url) {
        return new DriverManagerDataSource(url, CausalHarnessSupport.PRIMARY.getUsername(),
                CausalHarnessSupport.PRIMARY.getPassword());
    }
}
