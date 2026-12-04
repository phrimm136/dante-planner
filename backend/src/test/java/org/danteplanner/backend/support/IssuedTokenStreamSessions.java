package org.danteplanner.backend.support;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.auth.security.AccessTokenAuthenticator;
import org.danteplanner.backend.auth.security.AccessTokenStreamSessionProvider;
import org.danteplanner.backend.auth.service.SessionRevocationService;
import org.danteplanner.backend.auth.token.RefreshRotationService;
import org.danteplanner.backend.auth.token.RotationOutcome;
import org.danteplanner.backend.auth.token.TokenBlacklistService;
import org.danteplanner.backend.shared.sse.SessionStreamEnder;
import org.danteplanner.backend.shared.sse.StreamSessionProvider;
import org.danteplanner.backend.user.api.SessionEndHandler.SessionToken;
import org.danteplanner.backend.user.api.UserRole;

public abstract class IssuedTokenStreamSessions implements StreamSessionsContract {

    private static final Duration PAST_EXPIRY = Duration.ofMinutes(5);
    private static final Duration INVALIDATION_STAMP_STEP = Duration.ofSeconds(2);
    private static final Duration ACCESS_ISSUE_STEP = Duration.ofSeconds(1);

    private final TestJwt jwt;
    private final RefreshRotationService rotation;
    private final SessionRevocationService revocation;
    private final AccessTokenStreamSessionProvider provider;

    public record Tokens(TestJwt jwt, TokenBlacklistService blacklist, RefreshRotationService rotation) {
    }

    protected IssuedTokenStreamSessions(Tokens tokens) {
        TestJwt jwt = tokens.jwt();
        TokenBlacklistService blacklist = tokens.blacklist();
        this.jwt = jwt;
        this.rotation = tokens.rotation();
        this.revocation = new SessionRevocationService(jwt.service(), blacklist, new SessionStreamEnder(
                new RecordingSseChannelSender(), new ObjectMapper(), new SimpleMeterRegistry()));
        this.provider = new AccessTokenStreamSessionProvider(
                jwt.service(), new AccessTokenAuthenticator(jwt.service(), blacklist), blacklist);
    }

    @Override
    public StreamSessionProvider sessions() {
        return provider;
    }

    @Override
    public String issueAccess(Long userId) {
        jwt.clock().advance(ACCESS_ISSUE_STEP);
        return jwt.service().generateAccessToken(userId, UserRole.NORMAL);
    }

    @Override
    public String issueExpiredAccess(Long userId) {
        Map<String, Object> payload = jwt.accessTokenPayload(userId);
        Date expired = Date.from(jwt.clock().instant().minus(PAST_EXPIRY));
        payload.put("iat", Date.from(expired.toInstant().minusMillis(jwt.properties().getAccessTokenExpiry())));
        payload.put("exp", expired);
        return jwt.sign(payload);
    }

    @Override
    public String issueRefresh(Long userId) {
        return jwt.service().generateRefreshToken(userId);
    }

    @Override
    public String rotate(String refreshToken) {
        if (!(rotation.rotate(refreshToken) instanceof RotationOutcome.Rotated rotated)) {
            throw new AssertionError("the presented refresh token did not rotate");
        }
        return rotated.newRefreshJwt();
    }

    @Override
    public void logOutBrowser(String accessToken, String refreshToken) {
        revocation.logout(List.of(new SessionToken.Access(accessToken), new SessionToken.Refresh(refreshToken)),
                UUID.randomUUID());
    }

    @Override
    public void logOutEveryDevice(Long userId) {
        jwt.clock().advance(INVALIDATION_STAMP_STEP);
        revocation.endAllSessions(userId);
    }
}
