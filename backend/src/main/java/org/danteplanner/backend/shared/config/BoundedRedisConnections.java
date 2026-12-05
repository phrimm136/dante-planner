package org.danteplanner.backend.shared.config;

import java.time.Duration;

import org.springframework.data.redis.connection.RedisConfiguration;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.lettuce.RedisCredentialsProviderFactory;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCredentialsProvider;
import io.lettuce.core.RedisURI;
import io.lettuce.core.StaticCredentialsProvider;
import io.lettuce.core.resource.ClientResources;

/**
 * Lettuce defaults an unconfigured connection to a minute-long command timeout, both on
 * {@link LettuceClientConfiguration} and on a {@link RedisURI} parsed from a {@code redis://}
 * string.
 */
public final class BoundedRedisConnections {

    public static final Duration COMMAND_TIMEOUT = Duration.ofMillis(3_000L);

    private BoundedRedisConnections() {
    }

    public static LettuceConnectionFactory connectionFactory(RedisStandaloneConfiguration configuration) {
        return new LettuceConnectionFactory(configuration, clientConfiguration(configuration).build());
    }

    public static LettuceConnectionFactory connectionFactory(
            RedisStandaloneConfiguration configuration, ClientResources clientResources) {
        return new LettuceConnectionFactory(configuration,
                clientConfiguration(configuration).clientResources(clientResources).build());
    }

    public static RedisClient redisClient(String host, int port) {
        return RedisClient.create(redisUri(host, port));
    }

    public static RedisClient redisClient(ClientResources clientResources, String host, int port) {
        return RedisClient.create(clientResources, redisUri(host, port));
    }

    /**
     * A Lettuce client keeps its URI private, so this is the only shape the bound can be asserted
     * on without opening a connection.
     */
    public static RedisURI redisUri(String host, int port) {
        return redisUri(new RedisStandaloneConfiguration(host, port), COMMAND_TIMEOUT);
    }

    public static RedisURI redisUri(RedisStandaloneConfiguration configuration, Duration timeout) {
        return RedisURI.builder()
                .withHost(configuration.getHostName())
                .withPort(configuration.getPort())
                .withDatabase(configuration.getDatabase())
                .withTimeout(timeout)
                .withAuthentication(credentials(configuration))
                .build();
    }

    private static LettuceClientConfiguration.LettuceClientConfigurationBuilder clientConfiguration(
            RedisStandaloneConfiguration configuration) {
        return LettuceClientConfiguration.builder()
                .commandTimeout(COMMAND_TIMEOUT)
                .redisCredentialsProviderFactory(new RedisCredentialsProviderFactory() {
                    @Override
                    public RedisCredentialsProvider createCredentialsProvider(RedisConfiguration ignored) {
                        return credentials(configuration);
                    }
                });
    }

    private static RedisCredentialsProvider credentials(RedisConfiguration.WithAuthentication configuration) {
        return new StaticCredentialsProvider(configuration.getUsername(),
                configuration.getPassword().toOptional().orElse(null));
    }
}
