package org.danteplanner.backend.shared.config;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.micrometer.core.instrument.MeterRegistry;
import org.danteplanner.backend.shared.failure.OnUndeclared;
import org.danteplanner.backend.shared.gtid.GtidCapturingDataSource;
import org.danteplanner.backend.shared.gtid.GtidWriteCapture;
import org.danteplanner.backend.shared.gtid.TrackedPrimary;
import org.danteplanner.backend.shared.gtid.TrackingFacts;

/**
 * Boot's pool-metrics post-processor binds {@code hikaricp_*} meters onto {@code DataSource}
 * beans only, tagged with the pool name.
 */
@Configuration
@ConditionalOnProperty(name = "datasource.routing.enabled", havingValue = "true")
@EnableConfigurationProperties({
        DataSourceProperties.class,
        ReadSourceProperties.class,
        HikariTuningProperties.class})
public class RoutingDataSourceConfig {

    private final DataSourceProperties primaryProperties;
    private final ReadSourceProperties readSourceProperties;
    private final HikariTuningProperties hikariProperties;

    public RoutingDataSourceConfig(
            DataSourceProperties primaryProperties, ReadSourceProperties readSourceProperties) {
        this(primaryProperties, readSourceProperties, new HikariTuningProperties());
    }

    @Autowired
    public RoutingDataSourceConfig(
            DataSourceProperties primaryProperties,
            ReadSourceProperties readSourceProperties,
            HikariTuningProperties hikariProperties) {
        this.primaryProperties = primaryProperties;
        this.readSourceProperties = readSourceProperties;
        this.hikariProperties = hikariProperties;
    }

    public HikariConfig buildPrimaryHikariConfig() {
        HikariConfig config = new HikariConfig();
        config.setPoolName(PoolLedger.PRIMARY_POOL_NAME);
        applyEndpoint(config, ReadSourcesConfig.Credentials.of(primaryProperties));
        config.setMaximumPoolSize(switch (readSourceProperties.readOrder()) {
            case PRIMARY_FIRST -> PoolLedger.OREGON_PRIMARY_POOL;
            case REPLICA_FIRST -> PoolLedger.SEOUL_PRIMARY_POOL;
        });
        config.setConnectionTimeout(hikariProperties.getConnectionTimeout());
        return config;
    }

    static void applyEndpoint(HikariConfig config, ReadSourcesConfig.Credentials credentials) {
        config.setJdbcUrl(credentials.url());
        config.setUsername(credentials.username());
        config.setPassword(credentials.password());
        config.setConnectionInitSql(TimeoutHierarchy.LOCK_WAIT_INIT_SQL);
        // Connector/J lets the driver properties win over the same key in the URL query string.
        config.addDataSourceProperty(
                TimeoutHierarchy.SOCKET_TIMEOUT_PROPERTY,
                String.valueOf(TimeoutHierarchy.JDBC_SOCKET_TIMEOUT_MS));
        StatementCache.DRIVER_PROPERTIES.forEach(config::addDataSourceProperty);
    }

    @Bean
    public HikariDataSource primaryPool() {
        return new HikariDataSource(buildPrimaryHikariConfig());
    }

    @Bean
    public UndeclaredPrimaryAccessGuard undeclaredPrimaryAccessGuard(
            MeterRegistry meterRegistry,
            @Value("${datasource.routing.on-undeclared-primary}") OnUndeclared onUndeclared) {
        return new UndeclaredPrimaryAccessGuard(meterRegistry, onUndeclared);
    }

    @Bean
    public TrackedPrimary trackedPrimary(@Qualifier("primaryPool") HikariDataSource primaryPool) throws SQLException {
        return TrackedPrimary.parse(TrackingFacts.read(primaryPool), primaryPool);
    }

    @Bean
    @Primary
    public DataSource dataSource(
            GtidWriteCapture gtidWriteCapture,
            UndeclaredPrimaryAccessGuard undeclaredGuard,
            TrackedPrimary trackedPrimary,
            ReadSourceSelector readSourceSelector) {
        DataSource primary = new GtidCapturingDataSource(trackedPrimary, gtidWriteCapture);
        Map<Object, Object> targets = new HashMap<>();
        targets.put(RoutingKey.PRIMARY, primary);
        targets.put(RoutingKey.REPLICA, readSourceSelector);
        ReadOnlyRoutingDataSource routing = new ReadOnlyRoutingDataSource(undeclaredGuard);
        routing.setTargetDataSources(targets);
        routing.setDefaultTargetDataSource(primary);
        routing.afterPropertiesSet();
        return new LazyConnectionDataSourceProxy(routing);
    }
}
