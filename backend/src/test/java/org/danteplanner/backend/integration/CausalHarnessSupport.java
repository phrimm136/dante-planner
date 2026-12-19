package org.danteplanner.backend.integration;

import com.redis.testcontainers.RedisContainer;
import org.junit.jupiter.api.parallel.ResourceLock;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.Toxic;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.ProbeRounds;


/**
 * Base class for the causal-consistency integration tests: boots a shared MySQL
 * primary/replica pair wired with GTID replication, like a Seoul pod.
 *
 * <p>The pair is a process-wide singleton — the static containers start once and stay up
 * for the JVM lifetime, so every subclass context reuses the same replicating databases.
 * The app under test binds its main datasource to the primary via {@link DynamicPropertySource};
 * the harness exposes the primary and replica as qualified {@link JdbcTemplate} beans and hands
 * both to {@link ReplicationControl}.</p>
 */
@Import({CausalHarnessSupport.HarnessDataSourceConfig.class, PlannerSeeds.Config.class})
@ResourceLock(CausalHarnessSupport.SHARED_HARNESS)
abstract class CausalHarnessSupport {

    /**
     * The subclasses drive replication state and toxics through one primary/replica pair,
     * one Redis, and one Toxiproxy held as statics of the test JVM. Unlike the single-database
     * tests they cannot isolate by owning a database, so they serialize against each other instead.
     */
    static final String SHARED_HARNESS = "causal-harness";

    private static final Logger log = LoggerFactory.getLogger(CausalHarnessSupport.class);

    private static final String PRIMARY_ALIAS = "mysql-primary";
    private static final int MYSQL_INTERNAL_PORT = 3306;
    private static final String ROOT_USER = "root";
    private static final String REPL_USER = "repl";
    private static final String REPL_PASSWORD = "repl-pass";

    private static final String REDIS_IMAGE = "redis:7-alpine";
    private static final String AUTH_REDIS_ALIAS = "auth-redis";
    private static final String AUTH_REDIS_REPLICA_ALIAS = "auth-redis-replica";
    private static final int REDIS_INTERNAL_PORT = 6379;
    private static final int MARKER_WAIT_REPLICAS = 1;
    private static final String REPLICA_LINK_UP = "master_link_status:up";
    private static final String AUTH_REDIS_ACK_HOLD = "auth-redis-ack-hold";

    private static final String TOXIPROXY_IMAGE = "ghcr.io/shopify/toxiproxy:2.5.0";
    private static final String TOXIPROXY_ALIAS = "toxiproxy";
    private static final String APP_TO_PRIMARY_PROXY_NAME = "app-to-primary";
    private static final int PROXY_LISTEN_PORT = 8666;
    private static final String REPLICATION_PROXY_NAME = "replica-to-primary";
    private static final int REPLICATION_PROXY_LISTEN_PORT = 8667;
    private static final String OREGON_TO_PRIMARY_PROXY_NAME = "oregon-to-primary";
    static final int OREGON_PROXY_LISTEN_PORT = 8668;
    private static final String AUTH_REDIS_REPLICATION_PROXY_NAME = "auth-redis-replication";
    private static final int AUTH_REDIS_REPLICATION_LISTEN_PORT = 8670;
    private static final String AUTH_LOCAL_PROXY_NAME = "app-to-auth-local";
    private static final int AUTH_LOCAL_LISTEN_PORT = 8671;
    private static final String AUTH_LOCAL_BLACKHOLE = "auth-local-blackhole";
    private static final int SOURCE_CONNECT_RETRY_SECONDS = 1;
    private static final Set<RedisRole> HARNESS_ROLES = Set.of(RedisRole.AUTH, RedisRole.AUTH_LOCAL, RedisRole.RATE_LIMIT);

    private static final Network NETWORK = Network.newNetwork();

    // Relaxed durability and no performance_schema: throwaway test databases need no
    // crash-safety, and GTID replication depends on neither fsync timing nor
    // performance_schema — the flags cut boot time and per-instance memory.
    static final MySQLContainer PRIMARY = new MySQLContainer(SharedMySqlContainerSupport.MYSQL_IMAGE)
            .withTmpFs(java.util.Map.of("/var/lib/mysql", "rw,size=512m"))
            .withNetwork(NETWORK)
            .withNetworkAliases(PRIMARY_ALIAS)
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--server-id=1",
                    "--log-bin=mysql-bin",
                    "--binlog-format=ROW",
                    "--gtid-mode=ON",
                    "--enforce-gtid-consistency=ON",
                    "--session-track-gtids=OWN_GTID",
                    "--innodb-ft-enable-stopword=OFF",
                    // The data directory is a tmpfs, so a large buffer pool caches RAM in
                    // RAM; a test database is a schema and a few hundred rows.
                    "--innodb-buffer-pool-size=64M",
                    "--innodb-flush-log-at-trx-commit=0",
                    "--innodb-doublewrite=0",
                    "--sync-binlog=0",
                    "--performance-schema=OFF",
                    "--skip-name-resolve");

    static final MySQLContainer REPLICA = new MySQLContainer(SharedMySqlContainerSupport.MYSQL_IMAGE)
            .withTmpFs(java.util.Map.of("/var/lib/mysql", "rw,size=512m"))
            .withNetwork(NETWORK)
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--server-id=2",
                    "--log-bin=mysql-bin",
                    "--binlog-format=ROW",
                    "--gtid-mode=ON",
                    "--enforce-gtid-consistency=ON",
                    "--innodb-ft-enable-stopword=OFF",
                    // The data directory is a tmpfs, so a large buffer pool caches RAM in
                    // RAM; a test database is a schema and a few hundred rows.
                    "--innodb-buffer-pool-size=64M",
                    "--innodb-flush-log-at-trx-commit=0",
                    "--innodb-doublewrite=0",
                    "--sync-binlog=0",
                    "--performance-schema=OFF",
                    "--skip-name-resolve");

    static final RedisContainer AUTH_REDIS = new RedisContainer(REDIS_IMAGE)
            .withNetwork(NETWORK)
            .withNetworkAliases(AUTH_REDIS_ALIAS);

    static final RedisContainer AUTH_REDIS_REPLICA = new RedisContainer(REDIS_IMAGE)
            .withNetwork(NETWORK)
            .withNetworkAliases(AUTH_REDIS_REPLICA_ALIAS)
            .withCommand("redis-server", "--replicaof", TOXIPROXY_ALIAS,
                    String.valueOf(AUTH_REDIS_REPLICATION_LISTEN_PORT));

    static final RedisContainer RATE_LIMIT_REDIS = new RedisContainer(REDIS_IMAGE);

    static final ToxiproxyContainer TOXIPROXY = new ToxiproxyContainer(TOXIPROXY_IMAGE)
            .withNetwork(NETWORK)
            .withNetworkAliases(TOXIPROXY_ALIAS);

    static final Proxy APP_TO_PRIMARY_PROXY;

    static final Proxy REPLICATION_PROXY;

    static final Proxy OREGON_TO_PRIMARY_PROXY;

    static final Proxy AUTH_REDIS_REPLICATION_PROXY;

    static final Proxy AUTH_LOCAL_PROXY;

    static {
        PRIMARY.start();
        REPLICA.start();
        AUTH_REDIS.start();
        RATE_LIMIT_REDIS.start();
        TOXIPROXY.start();
        APP_TO_PRIMARY_PROXY = createAppToPrimaryProxy();
        REPLICATION_PROXY = createReplicationProxy();
        OREGON_TO_PRIMARY_PROXY = createOregonToPrimaryProxy();
        AUTH_REDIS_REPLICATION_PROXY = createProxy(AUTH_REDIS_REPLICATION_PROXY_NAME,
                AUTH_REDIS_REPLICATION_LISTEN_PORT, AUTH_REDIS_ALIAS + ":" + REDIS_INTERNAL_PORT);
        AUTH_REDIS_REPLICA.start();
        AUTH_LOCAL_PROXY = createProxy(AUTH_LOCAL_PROXY_NAME,
                AUTH_LOCAL_LISTEN_PORT, AUTH_REDIS_REPLICA_ALIAS + ":" + REDIS_INTERNAL_PORT);
        awaitAuthRedisReplicaLinked();
        wireReplication(new JdbcTemplate(adminDataSource(PRIMARY)), new JdbcTemplate(adminDataSource(REPLICA)));
    }

    @Autowired
    @Qualifier("primaryJdbcTemplate")
    private JdbcTemplate primaryJdbcTemplate;

    @Autowired
    @Qualifier("replicaJdbcTemplate")
    private JdbcTemplate replicaJdbcTemplate;

    @Autowired
    private RedisRoleHealth roleHealth;

    @Autowired
    protected RedisRoleProbe redisRoleProbe;

    protected ReplicationControl replicationControl;

    protected ToxiproxyControl toxiproxyControl;

    @DynamicPropertySource
    static void primaryDatasourceProperties(DynamicPropertyRegistry registry) {
        // The driver surfaces OWN_GTID session-state changes only when asked to track them,
        // so the app url mirrors production and the capture path is exercised for real.
        registry.add("spring.datasource.url", () -> JdbcUrls.withSessionStateTracking(PRIMARY.getJdbcUrl()));
        registry.add("spring.datasource.username", PRIMARY::getUsername);
        registry.add("spring.datasource.password", PRIMARY::getPassword);
        registry.add("spring.flyway.url", PRIMARY::getJdbcUrl);
        registry.add("spring.flyway.user", PRIMARY::getUsername);
        registry.add("spring.flyway.password", PRIMARY::getPassword);
        registry.add("redis.auth.host", AUTH_REDIS::getRedisHost);
        registry.add("redis.auth.port", AUTH_REDIS::getRedisPort);
        registry.add("redis.auth-local.host", TOXIPROXY::getHost);
        registry.add("redis.auth-local.port", CausalHarnessSupport::authLocalProxyPort);
        registry.add("redis.rate-limit.host", RATE_LIMIT_REDIS::getRedisHost);
        registry.add("redis.rate-limit.port", RATE_LIMIT_REDIS::getRedisPort);
        registry.add("freshness.marker.wait-replicas", () -> MARKER_WAIT_REPLICAS);
    }

    @BeforeEach
    void bootstrapReplicationControl() throws IOException {
        replicationControl = new ReplicationControl(primaryJdbcTemplate, replicaJdbcTemplate);
        replicaJdbcTemplate.execute("START REPLICA");
        toxiproxyControl = new ToxiproxyControl(APP_TO_PRIMARY_PROXY);
        toxiproxyControl.removeWan();
        toxiproxyControl.removeReplicationLatency();
        toxiproxyControl.restoreOregonPrimary();
        releaseAuthRedisReplicaAcks();
        healAuthLocal();
        ProbeRounds.until(redisRoleProbe, () -> HARNESS_ROLES.stream().allMatch(roleHealth::isAvailable),
                "this context's probe closing the breakers of the Redis roles the harness serves");
    }

    static int authLocalProxyPort() {
        return TOXIPROXY.getMappedPort(AUTH_LOCAL_LISTEN_PORT);
    }

    static void blackholeAuthLocal() throws IOException {
        AUTH_LOCAL_PROXY.toxics().timeout(AUTH_LOCAL_BLACKHOLE, ToxicDirection.UPSTREAM, 0);
    }

    static void healAuthLocal() throws IOException {
        for (Toxic toxic : AUTH_LOCAL_PROXY.toxics().getAll()) {
            toxic.remove();
        }
    }

    static void holdAuthRedisReplicaAcks() throws IOException {
        AUTH_REDIS_REPLICATION_PROXY.toxics().timeout(AUTH_REDIS_ACK_HOLD, ToxicDirection.UPSTREAM, 0);
    }

    static void releaseAuthRedisReplicaAcks() throws IOException {
        for (Toxic toxic : AUTH_REDIS_REPLICATION_PROXY.toxics().getAll()) {
            toxic.remove();
        }
    }

    static void awaitAuthRedisReplicaLinked() {
        try {
            Hang.until(() -> authRedisReplicaInfo().contains(REPLICA_LINK_UP), "the auth Redis replica linking");
        } catch (AssertionError notLinked) {
            notLinked.addSuppressed(new IllegalStateException("INFO replication:\n" + authRedisReplicaInfo()
                    + "\nreplica log:\n" + AUTH_REDIS_REPLICA.getLogs()));
            throw notLinked;
        }
    }

    private static String authRedisReplicaInfo() {
        try {
            return AUTH_REDIS_REPLICA.execInContainer("redis-cli", "INFO", "replication").getStdout();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Creates the app→primary Toxiproxy proxy: an additive path from the toxiproxy container to
     * {@code mysql-primary} that later phases route WAN and partition profiles through. The app's
     * own datasource still binds directly to the primary container ({@link #primaryDatasourceProperties}),
     * so this proxy carries no live traffic — it only holds the toxics the harness inspects.
     */
    private static Proxy createAppToPrimaryProxy() {
        try {
            ToxiproxyClient client = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort());
            return client.createProxy(
                    APP_TO_PRIMARY_PROXY_NAME,
                    "0.0.0.0:" + PROXY_LISTEN_PORT,
                    PRIMARY_ALIAS + ":" + MYSQL_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the app→primary Toxiproxy proxy", e);
        }
    }

    private static Proxy createProxy(String name, int listenPort, String upstream) {
        try {
            ToxiproxyClient client = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort());
            return client.createProxy(name, "0.0.0.0:" + listenPort, upstream);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the " + name + " Toxiproxy proxy", e);
        }
    }

    private static Proxy createReplicationProxy() {
        try {
            ToxiproxyClient client = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort());
            return client.createProxy(
                    REPLICATION_PROXY_NAME,
                    "0.0.0.0:" + REPLICATION_PROXY_LISTEN_PORT,
                    PRIMARY_ALIAS + ":" + MYSQL_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the replica→primary Toxiproxy proxy", e);
        }
    }

    private static Proxy createOregonToPrimaryProxy() {
        try {
            ToxiproxyClient client = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort());
            return client.createProxy(
                    OREGON_TO_PRIMARY_PROXY_NAME,
                    "0.0.0.0:" + OREGON_PROXY_LISTEN_PORT,
                    PRIMARY_ALIAS + ":" + MYSQL_INTERNAL_PORT);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create the Oregon→primary Toxiproxy proxy", e);
        }
    }

    /**
     * Establishes GTID replication from the freshly booted replica to the primary.
     *
     * <p>Purges the primary's pre-replication history on the replica ({@code gtid_purged}) so the
     * two independently bootstrapped databases do not fight over their own init transactions, then
     * points the replica at the primary through {@link #REPLICATION_PROXY} with {@code SOURCE_AUTO_POSITION=1} — the same incantation
     * as the RDS migration runbook.</p>
     */
    private static void wireReplication(JdbcTemplate primary, JdbcTemplate replica) {
        primary.execute("CREATE USER IF NOT EXISTS '" + REPL_USER + "'@'%' "
                + "IDENTIFIED BY '" + REPL_PASSWORD + "'");
        primary.execute("GRANT REPLICATION SLAVE ON *.* TO '" + REPL_USER + "'@'%'");
        primary.execute("FLUSH PRIVILEGES");

        String primaryGtid = primary.queryForObject("SELECT @@GLOBAL.gtid_executed", String.class);

        replica.execute("STOP REPLICA");
        replica.execute("RESET REPLICA ALL");
        replica.execute("RESET BINARY LOGS AND GTIDS");
        if (primaryGtid != null && !primaryGtid.isBlank()) {
            replica.execute("SET GLOBAL gtid_purged = '" + primaryGtid.replaceAll("\\s+", "") + "'");
        }
        replica.execute("CHANGE REPLICATION SOURCE TO "
                + "SOURCE_HOST='" + TOXIPROXY_ALIAS + "', "
                + "SOURCE_PORT=" + REPLICATION_PROXY_LISTEN_PORT + ", "
                + "SOURCE_USER='" + REPL_USER + "', "
                + "SOURCE_PASSWORD='" + REPL_PASSWORD + "', "
                + "SOURCE_SSL=1, "
                + "SOURCE_AUTO_POSITION=1, "
                + "SOURCE_CONNECT_RETRY=" + SOURCE_CONNECT_RETRY_SECONDS);
        replica.execute("START REPLICA");
        log.info("GTID replication wired: replica {} following primary {}",
                REPLICA.getJdbcUrl(), PRIMARY.getJdbcUrl());
    }

    private static DataSource adminDataSource(MySQLContainer container) {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource();
        dataSource.setDriverClassName(container.getDriverClassName());
        dataSource.setUrl(container.getJdbcUrl());
        dataSource.setUsername(ROOT_USER);
        dataSource.setPassword(container.getPassword());
        dataSource.setSuppressClose(true);
        return dataSource;
    }

    /**
     * Exposes the primary and replica as distinct qualified {@link JdbcTemplate} beans, each backed
     * by its own root-privileged connection to the corresponding container so the harness can drive
     * replication control alongside ordinary reads and writes.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class HarnessDataSourceConfig {

        @Bean
        JdbcTemplate primaryJdbcTemplate() {
            return new JdbcTemplate(adminDataSource(PRIMARY));
        }

        @Bean
        JdbcTemplate replicaJdbcTemplate() {
            return new JdbcTemplate(adminDataSource(REPLICA));
        }
    }
}
