package org.danteplanner.backend.integration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;

final class MigrationReplay implements AutoCloseable {

    private final String schema;
    private final String url;
    private final MigrationVersion named;
    private final JdbcTemplate jdbc;

    private MigrationReplay(String schema, String url, MigrationVersion named) {
        this.schema = schema;
        this.url = url;
        this.named = named;
        this.jdbc = new JdbcTemplate(new DriverManagerDataSource(url,
                SharedMySqlContainerSupport.MYSQL.getUsername(), SharedMySqlContainerSupport.MYSQL.getPassword()));
    }

    static MigrationReplay before(String migrationDescription) {
        String schema = "replay_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:mysql://" + SharedMySqlContainerSupport.MYSQL.getHost() + ":"
                + SharedMySqlContainerSupport.MYSQL.getFirstMappedPort() + "/" + schema + "?serverTimezone=UTC";
        execute("CREATE DATABASE " + schema);
        try {
            List<MigrationInfo> all = List.of(flyway(url, MigrationVersion.LATEST).info().all());
            int index = indexOf(all, migrationDescription);
            flyway(url, all.get(index - 1).getVersion()).migrate();
            return new MigrationReplay(schema, url, all.get(index).getVersion());
        } catch (RuntimeException e) {
            execute("DROP DATABASE IF EXISTS " + schema);
            throw e;
        }
    }

    JdbcTemplate jdbc() {
        return jdbc;
    }

    void migrateOne() {
        flyway(url, named).migrate();
    }

    @Override
    public void close() {
        execute("DROP DATABASE IF EXISTS " + schema);
    }

    private static Flyway flyway(String url, MigrationVersion target) {
        return Flyway.configure()
                .dataSource(url, SharedMySqlContainerSupport.MYSQL.getUsername(),
                        SharedMySqlContainerSupport.MYSQL.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .validateOnMigrate(false)
                .sqlMigrationPrefix("V")
                .sqlMigrationSeparator("__")
                .sqlMigrationSuffixes(".sql")
                .target(target)
                .load();
    }

    private static int indexOf(List<MigrationInfo> all, String description) {
        List<Integer> matches = IntStream.range(0, all.size())
                .filter(i -> all.get(i).getDescription().equals(description))
                .boxed()
                .toList();
        if (matches.size() != 1 || matches.getFirst() == 0) {
            throw new IllegalArgumentException(
                    "expected one migration after the first described as '" + description + "', found at " + matches);
        }
        return matches.getFirst();
    }

    private static void execute(String sql) {
        try (Connection connection = DriverManager.getConnection(SharedMySqlContainerSupport.MYSQL.getJdbcUrl(),
                        SharedMySqlContainerSupport.MYSQL.getUsername(), SharedMySqlContainerSupport.MYSQL.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }
}
