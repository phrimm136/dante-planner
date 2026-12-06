package org.danteplanner.backend.shared.config;

import org.springframework.data.redis.connection.RedisPassword;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.config.RedisConnectionConfig.Endpoints.Endpoint;

import static org.assertj.core.api.Assertions.assertThat;

class RedisConnectionConfigTest {

    private static final String HOST = "redis.internal";
    private static final int PORT = 6379;
    private static final String PASSWORD = "secret";

    private static Endpoint withPassword(String password) {
        return new Endpoint(HOST, PORT, Integer.parseInt(Endpoint.DEFAULT_BUCKET_TTL_SECONDS), password);
    }

    @Test
    void standaloneConfiguration_WhenThePasswordIsEmpty_SetsNone() {
        assertThat(RedisConnectionConfig.standaloneConfiguration(withPassword("")).getPassword())
                .isEqualTo(RedisPassword.none());
    }

    @Test
    void standaloneConfiguration_WhenThePasswordIsBlank_SetsNone() {
        assertThat(RedisConnectionConfig.standaloneConfiguration(withPassword("  ")).getPassword())
                .isEqualTo(RedisPassword.none());
    }

    @Test
    void standaloneConfiguration_WhenThePasswordIsGiven_SetsIt() {
        assertThat(RedisConnectionConfig.standaloneConfiguration(withPassword(PASSWORD)).getPassword())
                .isEqualTo(RedisPassword.of(PASSWORD));
    }
}
