package org.danteplanner.backend.shared.freshness;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.Assert;
import org.springframework.validation.annotation.Validated;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.StaticCredentialsProvider;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.output.MapOutput;
import io.lettuce.core.protocol.AsyncCommand;
import io.lettuce.core.protocol.Command;
import io.lettuce.core.protocol.CommandArgs;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.resource.ClientResources;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.validator.constraints.time.DurationMin;

import org.danteplanner.backend.shared.config.BoundedRedisConnections;
import org.danteplanner.backend.shared.config.ReadSourceSelector;
import org.danteplanner.backend.shared.failure.OnUndeclared;
import org.danteplanner.backend.shared.gtid.GtidWriteCapture;
import org.danteplanner.backend.shared.redis.RedisRole;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;

@Slf4j
public class MarkerStore implements AutoCloseable {

    public static final String RAISE_FAILURES = "freshness.marker.raise.failures";
    public static final String RAISE_ABANDONED = "freshness.marker.raise.abandoned";
    public static final String WAIT_TIMEOUTS = "freshness.marker.wait.timeouts";

    static final Duration RAISE_CONNECT_TIMEOUT = Duration.ofSeconds(1);
    static final Duration RAISE_MARGIN = Duration.ofMillis(500);

    private static final String SEQUENCE_RANGE_START = ":1-";
    private static final String SOURCE_SEPARATOR = ",";

    public sealed interface MarkerView {

        record Absent() implements MarkerView {
        }

        record At(String gtidSet) implements MarkerView {
        }

        record Unknown() implements MarkerView {
        }
    }

    public sealed interface MarkerQuery {

        record None() implements MarkerQuery {
        }

        record Read(Set<FreshnessScope> scopes) implements MarkerQuery {

            public Read {
                Assert.notEmpty(scopes, "a marker read names at least one scope");
                scopes = Set.copyOf(scopes);
            }
        }

        static MarkerQuery of(ReadSourceSelector.Authority authority, Collection<FreshnessScope> scopes) {
            return switch (authority) {
                case PRIMARY -> new None();
                case REPLICA -> scopes.isEmpty() ? new None() : new Read(Set.copyOf(scopes));
            };
        }
    }

    public record Source(RedisRole role, StringRedisTemplate store) {
    }

    @ConfigurationProperties(prefix = "freshness.marker")
    @Validated
    public record Settings(
            @Min(0) int waitReplicas,
            @NotNull @DurationMin(millis = 1) Duration waitBound,
            @NotNull @DurationMin(millis = 1) Duration ttl,
            @DefaultValue("count") OnUndeclared onUndeclared) {

        @AssertTrue(message = "freshness.marker.wait-bound must stay under the Redis command timeout, "
                + "or WAIT fails as a raise failure instead of answering")
        public boolean isWaitBoundUnderTheCommandTimeout() {
            return waitBound == null || waitBound.compareTo(BoundedRedisConnections.COMMAND_TIMEOUT) < 0;
        }
    }

    private final List<Source> readSources;
    private final RedisRoleHealth roleHealth;
    private final Settings settings;
    private final RaiseBatcher raiseBatcher;

    public MarkerStore(
            LettuceConnectionFactory writeStore,
            ClientResources clientResources,
            List<Source> readSources,
            RedisRoleHealth roleHealth,
            Settings settings,
            MeterRegistry meterRegistry) {
        this.readSources = List.copyOf(readSources);
        this.roleHealth = roleHealth;
        this.settings = settings;
        this.raiseBatcher = new RaiseBatcher(() -> raiseEndpoint(writeStore, clientResources),
                settings.waitReplicas(), settings.waitBound(), RAISE_MARGIN, meterRegistry.counter(RAISE_FAILURES),
                meterRegistry.counter(WAIT_TIMEOUTS), meterRegistry.counter(RAISE_ABANDONED), System::nanoTime,
                RaiseBatcher.CallerBound.PRODUCTION);
    }

    public void raise(FreshnessDeclaration.Scopes scopes, String gtidSet) {
        String[] keys = scopes.scopes().stream().map(FreshnessScope::key).distinct().toArray(String[]::new);
        raiseBatcher.raise(keys, raiseArguments(settings.ttl(), gtidSet));
    }

    public Map<FreshnessScope, MarkerView> read(MarkerQuery.Read query) {
        List<FreshnessScope> requested = List.copyOf(query.scopes());
        for (Source source : readSources) {
            if (!roleHealth.isAvailable(source.role())) {
                continue;
            }
            try {
                return readFrom(source, requested);
            } catch (DataAccessException | RedisException e) {
                log.warn("Freshness markers not read from {}: trying the next source", source.role().label(), e);
            }
        }
        Map<FreshnessScope, MarkerView> unknown = new LinkedHashMap<>();
        requested.forEach(scope -> unknown.put(scope, new MarkerView.Unknown()));
        return unknown;
    }

    @Override
    public void close() {
        raiseBatcher.close();
    }

    private static RaiseBatcher.Endpoint raiseEndpoint(
            LettuceConnectionFactory writeStore, ClientResources clientResources) {
        RedisStandaloneConfiguration configuration = writeStore.getStandaloneConfiguration();
        RedisURI uri = BoundedRedisConnections.redisUri(configuration.getHostName(), configuration.getPort());
        uri.setDatabase(configuration.getDatabase());
        configuration.getPassword().toOptional()
                .ifPresent(password -> uri.setCredentialsProvider(new StaticCredentialsProvider(null, password)));
        RedisClient client = BoundedRedisConnections.redisClient(
                clientResources, configuration.getHostName(), configuration.getPort());
        client.setOptions(ClientOptions.builder()
                .autoReconnect(false)
                .socketOptions(SocketOptions.builder().connectTimeout(RAISE_CONNECT_TIMEOUT).build())
                .build());
        return new RaiseBatcher.Endpoint(client, uri);
    }

    private static Map<FreshnessScope, MarkerView> readFrom(Source source, List<FreshnessScope> scopes) {
        return source.store().execute((RedisCallback<Map<FreshnessScope, MarkerView>>) connection -> {
            List<AsyncCommand<byte[], byte[], Map<byte[], byte[]>>> commands =
                    scopes.stream().map(MarkerStore::markerOf).toList();
            @SuppressWarnings("unchecked")
            RedisAsyncCommands<byte[], byte[]> shared = (RedisAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
            shared.getStatefulConnection().dispatch(commands);
            if (!LettuceFutures.awaitAll(BoundedRedisConnections.COMMAND_TIMEOUT, commands.toArray(new Future<?>[0]))) {
                throw new RedisCommandTimeoutException("freshness markers not answered within "
                        + BoundedRedisConnections.COMMAND_TIMEOUT);
            }
            Map<FreshnessScope, MarkerView> views = new LinkedHashMap<>();
            for (int i = 0; i < scopes.size(); i++) {
                views.put(scopes.get(i), viewOf(decoded(commands.get(i).join())));
            }
            return views;
        });
    }

    private static AsyncCommand<byte[], byte[], Map<byte[], byte[]>> markerOf(FreshnessScope scope) {
        return new AsyncCommand<>(new Command<>(CommandType.HGETALL, new MapOutput<>(ByteArrayCodec.INSTANCE),
                new CommandArgs<>(ByteArrayCodec.INSTANCE).addKey(scope.key().getBytes(StandardCharsets.UTF_8))));
    }

    private static Map<String, String> decoded(Map<byte[], byte[]> raw) {
        Map<String, String> fields = new LinkedHashMap<>();
        raw.forEach((field, value) ->
                fields.put(new String(field, StandardCharsets.UTF_8), new String(value, StandardCharsets.UTF_8)));
        return fields;
    }

    static MarkerView viewOf(Map<String, String> marker) {
        if (marker.isEmpty()) {
            return new MarkerView.Absent();
        }
        return new MarkerView.At(new TreeMap<>(marker).entrySet().stream()
                .map(entry -> entry.getKey() + SEQUENCE_RANGE_START + entry.getValue())
                .collect(Collectors.joining(SOURCE_SEPARATOR)));
    }

    static String[] raiseArguments(Duration ttl, String gtidSet) {
        List<String> arguments = new ArrayList<>();
        arguments.add(String.valueOf(ttl.toMillis()));
        highestSequences(gtidSet).forEach((uuid, sequence) -> {
            arguments.add(uuid);
            arguments.add(String.valueOf(sequence));
        });
        return arguments.toArray(String[]::new);
    }

    static Map<String, Long> highestSequences(String gtidSet) {
        return GtidWriteCapture.intervalsOf(gtidSet).collect(Collectors.toMap(
                interval -> interval.key().toLowerCase(Locale.ROOT),
                GtidWriteCapture.KeyedInterval::end,
                Math::max,
                TreeMap::new));
    }
}
