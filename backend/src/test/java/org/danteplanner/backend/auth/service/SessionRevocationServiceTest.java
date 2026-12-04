package org.danteplanner.backend.auth.service;

import org.danteplanner.backend.auth.token.LogoutRevocation;
import org.danteplanner.backend.support.RecordingTokenBlacklist;
import org.danteplanner.backend.support.ScriptedFailuresCheck;
import org.danteplanner.backend.support.TestJwt;
import org.danteplanner.backend.user.api.UserRole;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.danteplanner.backend.shared.sse.SessionStreamEnder;
import org.danteplanner.backend.shared.sse.SseChannel;
import org.danteplanner.backend.shared.sse.SseChannelSender;
import org.danteplanner.backend.shared.sse.SseEnvelope;
import org.danteplanner.backend.support.TestJsonMappers;
import org.danteplanner.backend.user.api.SessionEndHandler.SessionToken;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Duration;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(ScriptedFailuresCheck.class)
class SessionRevocationServiceTest {

    private static final Long USER_ID = 123L;

    private final TestJwt jwt = new TestJwt();

    private final RecordingTokenBlacklist tokenBlacklist = new RecordingTokenBlacklist(jwt.clock());

    private static final UUID DEVICE = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    private final ObjectMapper objectMapper = TestJsonMappers.springDefaults();

    private final List<SessionEnd> sessionEnds = new ArrayList<>();

    /** What the channel was handed, and the revocations already written when it was. */
    private record SessionEnd(SseEnvelope envelope, List<LogoutRevocation> revokedBefore,
            Set<Long> invalidatedBefore) {
    }

    private final SseChannelSender channel = new SseChannelSender(null) {
        @Override
        public void sendOnce(String topic, String json) {
            sessionEnds.add(new SessionEnd(
                    objectMapper.readValue(json, SseEnvelope.Wire.class).on(SseChannel.fromTopic(topic)),
                    tokenBlacklist.revocations(), tokenBlacklist.invalidatedUserIds()));
        }
    };

    private SessionRevocationService sessionRevocationService;

    @BeforeEach
    void setUp() {
        sessionRevocationService = new SessionRevocationService(jwt.service(), tokenBlacklist,
                new SessionStreamEnder(channel, objectMapper, new SimpleMeterRegistry()));
    }

    private static SseEnvelope endedOnDevice() {
        return new SseEnvelope.SessionEnded(USER_ID, new SseEnvelope.Scope.Device(DEVICE));
    }

    private static SseEnvelope endedEverywhere() {
        return new SseEnvelope.SessionEnded(USER_ID, new SseEnvelope.Scope.EveryDevice());
    }

    private String accessToken() {
        return jwt.service().generateAccessToken(USER_ID, UserRole.NORMAL);
    }

    private String refreshToken() {
        return jwt.service().generateRefreshToken(USER_ID);
    }

    private Date accessExpiry(String token) {
        return jwt.service().validateAccessToken(token).expiration();
    }

    private LogoutRevocation.TokenRevocation refreshRevocation(String token) {
        return new LogoutRevocation.TokenRevocation(token, jwt.service().validateRefreshToken(token).expiration());
    }

    private LogoutRevocation.FamilyRevocation familyRevocation(String token) {
        return new LogoutRevocation.FamilyRevocation(
                TestJwt.familyIdOf(jwt.service().validateRefreshToken(token)));
    }

    /** logout is void: the revoked-session entry lands in Redis, observable only in a containerized test. */
    @Nested
    class LogoutTests {

        @Test
        void logout_WhenBothTokensValid_BlacklistsBoth() {
            // Arrange
            String accessToken = accessToken();
            String refreshToken = refreshToken();

            // Act
            sessionRevocationService.logout(List.of(new SessionToken.Access(accessToken), new SessionToken.Refresh(refreshToken)), DEVICE);

            // Assert
            assertThat(tokenBlacklist.revocations()).containsExactly(
                    new LogoutRevocation.TokenRevocation(accessToken, accessExpiry(accessToken)),
                    refreshRevocation(refreshToken), familyRevocation(refreshToken));
        }

        @Test
        void logout_WhenAccessTokenAbsent_BlacklistsOnlyRefresh() {
            // Arrange
            String refreshToken = refreshToken();

            // Act
            sessionRevocationService.logout(List.of(new SessionToken.Refresh(refreshToken)), DEVICE);

            // Assert - only refresh token blacklisted
            assertThat(tokenBlacklist.revocations()).containsExactly(
                    refreshRevocation(refreshToken), familyRevocation(refreshToken));
        }

        @Test
        void logout_WhenRefreshTokenAbsent_BlacklistsOnlyAccess() {
            // Arrange
            String accessToken = accessToken();

            // Act
            sessionRevocationService.logout(List.of(new SessionToken.Access(accessToken)), DEVICE);

            // Assert - only access token blacklisted
            assertThat(tokenBlacklist.revocations()).containsExactly(
                    new LogoutRevocation.TokenRevocation(accessToken, accessExpiry(accessToken)));
        }

        @Test
        void logout_WhenTheRefreshTokenIsAChild_RevokesItAndItsFamily() {
            String child = jwt.service().generateRefreshToken(USER_ID, "fam-1", "parent-jti");

            sessionRevocationService.logout(List.of(new SessionToken.Refresh(child)), DEVICE);

            assertThat(tokenBlacklist.revocations()).containsExactly(
                    refreshRevocation(child), new LogoutRevocation.FamilyRevocation("fam-1"));
        }

        @Test
        void logout_WhenTheRefreshTokenHasNoFamily_RevokesNothing() {
            String withoutFamily = jwt.refreshTokenWithoutFamily(USER_ID);

            sessionRevocationService.logout(List.of(new SessionToken.Refresh(withoutFamily)), DEVICE);

            assertThat(tokenBlacklist.revocations()).isEmpty();
        }

        @Test
        void logout_WhenBothTokensAbsent_DoesNothing() {
            // Act
            sessionRevocationService.logout(List.of(), DEVICE);

            // Assert - nothing present to revoke
            assertThat(tokenBlacklist.revocations()).isEmpty();
            assertThat(tokenBlacklist.size()).isZero();
        }

        @Test
        void logout_WhenInvalidAccessToken_SkipsBlacklist() {
            // Arrange
            String invalidAccessToken = accessToken();
            jwt.clock().advance(Duration.ofMillis(jwt.properties().getAccessTokenExpiry()).plusSeconds(1));
            String validRefreshToken = refreshToken();

            // Act
            sessionRevocationService.logout(List.of(new SessionToken.Access(invalidAccessToken), new SessionToken.Refresh(validRefreshToken)), DEVICE);

            // Assert - only refresh token blacklisted
            assertThat(tokenBlacklist.revocations()).containsExactly(
                    refreshRevocation(validRefreshToken), familyRevocation(validRefreshToken));
        }

        @Test
        void logout_WhenInvalidRefreshToken_SkipsBlacklist() {
            // Arrange
            String validAccessToken = accessToken();
            String invalidRefreshToken = "invalid-refresh";

            // Act
            sessionRevocationService.logout(List.of(new SessionToken.Access(validAccessToken), new SessionToken.Refresh(invalidRefreshToken)), DEVICE);

            // Assert - only access token blacklisted
            assertThat(tokenBlacklist.revocations()).containsExactly(
                    new LogoutRevocation.TokenRevocation(validAccessToken, accessExpiry(validAccessToken)));
        }
    }

    @Nested
    class SessionStreamTests {

        @Test
        void logout_WhenTheAccessTokenIsValid_EndsThatDevicesStreamsAfterTheRevocation() {
            String accessToken = accessToken();

            sessionRevocationService.logout(List.of(new SessionToken.Access(accessToken)), DEVICE);

            assertThat(sessionEnds).containsExactly(new SessionEnd(endedOnDevice(),
                    List.of(new LogoutRevocation.TokenRevocation(accessToken, accessExpiry(accessToken))), Set.of()));
        }

        @Test
        void logout_WhenBothTokensNameTheUser_EndsTheStreamsOnce() {
            sessionRevocationService.logout(
                    List.of(new SessionToken.Access(accessToken()), new SessionToken.Refresh(refreshToken())), DEVICE);

            assertThat(sessionEnds).extracting(SessionEnd::envelope).containsExactly(endedOnDevice());
        }

        @Test
        void logout_WhenOnlyTheRefreshTokenIsValid_EndsThatUsersStreams() {
            String refreshToken = refreshToken();

            sessionRevocationService.logout(List.of(new SessionToken.Refresh(refreshToken)), DEVICE);

            assertThat(sessionEnds).containsExactly(new SessionEnd(endedOnDevice(),
                    List.of(refreshRevocation(refreshToken), familyRevocation(refreshToken)), Set.of()));
        }

        @Test
        void logout_WhenNoTokenIsValid_EndsNoStream() {
            sessionRevocationService.logout(
                    List.of(new SessionToken.Access("invalid-access"), new SessionToken.Refresh("invalid-refresh")),
                    DEVICE);

            assertThat(sessionEnds).isEmpty();
        }

        @Test
        void logoutAll_WhenCalled_EndsEveryDevicesStreamsAfterTheInvalidation() {
            sessionRevocationService.logoutAll(USER_ID, List.of(new SessionToken.Access(accessToken())));

            assertThat(sessionEnds).containsExactly(new SessionEnd(endedEverywhere(), List.of(), Set.of(USER_ID)));
        }

        @Test
        void endAllSessions_WhenCalled_EndsEveryDevicesStreamsAfterTheInvalidation() {
            sessionRevocationService.endAllSessions(USER_ID);

            assertThat(sessionEnds).containsExactly(new SessionEnd(endedEverywhere(), List.of(), Set.of(USER_ID)));
        }

        @Test
        void endAllSessions_WhenTheInvalidationFails_EndsNoStream() {
            tokenBlacklist.failNext(RecordingTokenBlacklist.Operation.INVALIDATE_USER_TOKENS,
                    new RedisConnectionFailureException("token store unreachable"));

            assertThatThrownBy(() -> sessionRevocationService.endAllSessions(USER_ID))
                    .isInstanceOf(RedisConnectionFailureException.class)
                    .hasMessage("token store unreachable");
            assertThat(sessionEnds).isEmpty();
        }

        @Test
        void endSession_WhenCalled_EndsThatDevicesStreams() {
            sessionRevocationService.endSession(List.of(new SessionToken.Access(accessToken())), DEVICE);

            assertThat(sessionEnds).extracting(SessionEnd::envelope).containsExactly(endedOnDevice());
        }
    }

    @Nested
    class FailedSessionEndTests {

        private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

        private SessionRevocationService failingWith(RuntimeException failure) {
            SseChannelSender failing = new SseChannelSender(null) {
                @Override
                public void sendOnce(String topic, String json) {
                    throw failure;
                }
            };
            return new SessionRevocationService(jwt.service(), tokenBlacklist,
                    new SessionStreamEnder(failing, objectMapper, meters));
        }

        private double dropped() {
            return meters.get("sse.publish.dropped").tag("channel", "USER").counter().count();
        }

        private double failed() {
            return meters.get("sse.publish.session_end_failed").counter().count();
        }

        @Test
        void logout_WhenTheChannelIsUnreachable_StillRevokesAndCountsTheDrop() {
            String accessToken = accessToken();

            failingWith(new RedisConnectionFailureException("primary unreachable"))
                    .logout(List.of(new SessionToken.Access(accessToken)), DEVICE);

            assertThat(tokenBlacklist.revocations()).containsExactly(
                    new LogoutRevocation.TokenRevocation(accessToken, accessExpiry(accessToken)));
            assertThat(dropped()).isEqualTo(1.0);
        }

        @Test
        void logout_WhenTheSendFailsWithAWrappedRedisFailure_StillRevokesAndCountsTheFailure() {
            String accessToken = accessToken();

            failingWith(new IllegalStateException(new RedisConnectionFailureException("primary unreachable")))
                    .logout(List.of(new SessionToken.Access(accessToken)), DEVICE);

            assertThat(tokenBlacklist.revocations()).containsExactly(
                    new LogoutRevocation.TokenRevocation(accessToken, accessExpiry(accessToken)));
            assertThat(failed()).isEqualTo(1.0);
        }

        @Test
        void endAllSessions_WhenTheChannelIsUnreachable_StillInvalidatesAndCountsTheDrop() {
            failingWith(new RedisConnectionFailureException("primary unreachable")).endAllSessions(USER_ID);

            assertThat(tokenBlacklist.invalidatedUserIds()).containsExactly(USER_ID);
            assertThat(dropped()).isEqualTo(1.0);
        }

        @Test
        void endAllSessions_WhenTheSendFailsWithAWrappedRedisFailure_StillInvalidatesAndCountsTheFailure() {
            failingWith(new IllegalStateException(new RedisConnectionFailureException("primary unreachable")))
                    .endAllSessions(USER_ID);

            assertThat(tokenBlacklist.invalidatedUserIds()).containsExactly(USER_ID);
            assertThat(failed()).isEqualTo(1.0);
        }
    }

    @Nested
    class SessionEndTests {

        @Test
        void endAllSessions_WhenCalled_InvalidatesUserTokens() {
            sessionRevocationService.endAllSessions(USER_ID);

            assertThat(tokenBlacklist.invalidatedUserIds()).containsExactly(USER_ID);
        }

        @Test
        void endAllSessions_WhenTokenStoreUnreachable_Throws() {
            RedisConnectionFailureException unreachable = new RedisConnectionFailureException("token store unreachable");
            tokenBlacklist.failNext(RecordingTokenBlacklist.Operation.INVALIDATE_USER_TOKENS, unreachable);

            assertThatThrownBy(() -> sessionRevocationService.endAllSessions(USER_ID))
                    .isInstanceOf(RedisConnectionFailureException.class)
                    .hasMessage("token store unreachable");
            assertThat(tokenBlacklist.failed()).containsExactly(new RecordingTokenBlacklist.Failed(
                    RecordingTokenBlacklist.Operation.INVALIDATE_USER_TOKENS, unreachable));
        }

        @Test
        void endSession_WhenBothTokensValid_RevokesBoth() {
            String accessToken = accessToken();
            String refreshToken = refreshToken();

            sessionRevocationService.endSession(List.of(new SessionToken.Access(accessToken), new SessionToken.Refresh(refreshToken)), DEVICE);

            assertThat(tokenBlacklist.revocations()).containsExactly(
                    new LogoutRevocation.TokenRevocation(accessToken, accessExpiry(accessToken)),
                    refreshRevocation(refreshToken), familyRevocation(refreshToken));
        }
    }
}
