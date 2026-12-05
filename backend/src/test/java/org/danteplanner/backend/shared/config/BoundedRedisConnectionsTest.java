package org.danteplanner.backend.shared.config;

import java.time.Duration;

import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import io.lettuce.core.RedisCredentials;
import io.lettuce.core.RedisCredentialsProvider;
import io.lettuce.core.RedisURI;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.config.RedisConnectionConfig.Endpoints.Endpoint;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the bound carried by both shapes of Redis connection this application opens: the
 * Spring Data connection factory and the raw Lettuce client the rate-limit buckets ride on.
 */
class BoundedRedisConnectionsTest {

    private static final String HOST = "127.0.0.1";
    private static final int PORT = 6379;
    private static final String PASSWORD = "secret";

    @Test
    void connectionFactory_WhenBuilt_CarriesBoundedCommandTimeout() {
        LettuceConnectionFactory factory =
                BoundedRedisConnections.connectionFactory(new RedisStandaloneConfiguration(HOST, PORT));

        assertThat(factory.getClientConfiguration().getCommandTimeout())
                .isEqualTo(BoundedRedisConnections.COMMAND_TIMEOUT);
    }

    @Test
    void redisUri_WhenBuilt_CarriesBoundedTimeoutRatherThanLettuceDefault() {
        RedisURI uri = BoundedRedisConnections.redisUri(HOST, PORT);

        assertThat(uri.getHost()).isEqualTo(HOST);
        assertThat(uri.getPort()).isEqualTo(PORT);
        assertThat(uri.getTimeout()).isEqualTo(BoundedRedisConnections.COMMAND_TIMEOUT);
        assertThat(uri.getTimeout())
                .as("a bound equal to the default would make this suite vacuous")
                .isLessThan(RedisURI.DEFAULT_TIMEOUT_DURATION);
    }

    @Test
    void connectionFactory_WhenPasswordConfigured_AuthenticatesWithAnImmediateProvider() {
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration(HOST, PORT);
        configuration.setPassword(RedisPassword.of(PASSWORD));
        LettuceConnectionFactory factory = BoundedRedisConnections.connectionFactory(configuration);

        RedisCredentialsProvider provider = factory.getClientConfiguration().getRedisCredentialsProviderFactory()
                .orElseThrow().createCredentialsProvider(configuration);

        assertThat(immediateCredentials(provider).getPassword()).isEqualTo(PASSWORD.toCharArray());
    }

    @Test
    void redisUri_WhenProbeEndpointHasPassword_AuthenticatesWithAnImmediateProvider() {
        Endpoint endpoint = new Endpoint(HOST, PORT, Integer.parseInt(Endpoint.DEFAULT_BUCKET_TTL_SECONDS), PASSWORD);

        RedisURI uri = BoundedRedisConnections.redisUri(
                RedisConnectionConfig.standaloneConfiguration(endpoint), BoundedRedisConnections.COMMAND_TIMEOUT);

        assertThat(immediateCredentials(uri.getCredentialsProvider()).getPassword())
                .isEqualTo(PASSWORD.toCharArray());
    }

    @Test
    void redisUri_WhenProbeEndpointHasEmptyPassword_SendsNoCredentials() {
        RedisURI uri = BoundedRedisConnections.redisUri(
                RedisConnectionConfig.standaloneConfiguration(Endpoint.at(HOST, PORT)),
                BoundedRedisConnections.COMMAND_TIMEOUT);

        RedisCredentials credentials = immediateCredentials(uri.getCredentialsProvider());
        assertThat(credentials.hasPassword()).isFalse();
        assertThat(credentials.hasUsername()).isFalse();
    }

    @Test
    void commandTimeout_WhenRead_IsThreeSeconds() {
        assertThat(BoundedRedisConnections.COMMAND_TIMEOUT).isEqualTo(Duration.ofSeconds(3));
    }

    private static RedisCredentials immediateCredentials(RedisCredentialsProvider provider) {
        assertThat(provider).isInstanceOf(RedisCredentialsProvider.ImmediateRedisCredentialsProvider.class);
        return ((RedisCredentialsProvider.ImmediateRedisCredentialsProvider) provider).resolveCredentialsNow();
    }
}
