package org.danteplanner.backend.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.auth.exception.InvalidTokenException;
import org.danteplanner.backend.auth.token.AccessClaims;
import org.danteplanner.backend.auth.token.LogoutRevocation;
import org.danteplanner.backend.auth.token.RefreshClaims;
import org.danteplanner.backend.auth.token.TokenBlacklistService;
import org.danteplanner.backend.auth.token.TokenValidator;
import org.danteplanner.backend.shared.sse.SessionStreamEnder;
import org.danteplanner.backend.shared.sse.SseEnvelope;
import org.danteplanner.backend.user.api.SessionEndHandler;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Closes sessions: one device's, every device's, and those of an account leaving the service.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SessionRevocationService implements SessionEndHandler {

    private final TokenValidator tokenValidator;
    private final TokenBlacklistService tokenBlacklistService;
    private final SessionStreamEnder sessionStreamEnder;

    private record TokenRevocations(Long userId, List<LogoutRevocation> revocations) {

        private TokenRevocations {
            revocations = List.copyOf(revocations);
        }
    }

    public void logout(List<SessionToken> tokens, UUID deviceId) {
        log.info("Processing logout");

        List<TokenRevocations> revoked = tokens.stream()
                .flatMap(token -> switch (token) {
                    case SessionToken.Access access -> accessRevocations(access.token()).stream();
                    case SessionToken.Refresh refresh -> refreshRevocations(refresh.token()).stream();
                })
                .toList();

        tokenBlacklistService.revokeLogoutSession(
                revoked.stream().flatMap(revocations -> revocations.revocations().stream()).toList());
        revoked.stream()
                .map(TokenRevocations::userId)
                .distinct()
                .forEach(userId -> sessionStreamEnder.endStreams(userId, new SseEnvelope.Scope.Device(deviceId)));

        log.info("Logout completed");
    }

    private List<TokenRevocations> accessRevocations(String accessToken) {
        try {
            AccessClaims accessClaims = tokenValidator.validateAccessToken(accessToken);
            return List.of(new TokenRevocations(accessClaims.userId(), List.of(
                    new LogoutRevocation.TokenRevocation(accessToken, accessClaims.expiration()))));
        } catch (InvalidTokenException e) {
            log.debug("Access token already invalid, skipping blacklist");
            return List.of();
        }
    }

    private List<TokenRevocations> refreshRevocations(String refreshToken) {
        try {
            RefreshClaims refreshClaims = tokenValidator.validateRefreshToken(refreshToken);
            return List.of(new TokenRevocations(refreshClaims.userId(), List.of(
                    new LogoutRevocation.TokenRevocation(refreshToken, refreshClaims.expiration()),
                    new LogoutRevocation.FamilyRevocation(refreshClaims.lineage().familyId()))));
        } catch (InvalidTokenException e) {
            log.debug("Refresh token already invalid, skipping blacklist");
            return List.of();
        }
    }

    public void logoutAll(Long userId, List<SessionToken> tokens) {
        log.info("Processing logout-all for user: {}", userId);

        tokenBlacklistService.invalidateUserTokens(userId);

        for (SessionToken token : tokens) {
            switch (token) {
                case SessionToken.Access access -> blacklist(access.token());
                case SessionToken.Refresh refresh -> { }
            }
        }

        sessionStreamEnder.endStreams(userId, new SseEnvelope.Scope.EveryDevice());

        log.info("Logout-all completed for user: {}", userId);
    }

    private void blacklist(String accessToken) {
        try {
            AccessClaims accessClaims = tokenValidator.validateAccessToken(accessToken);
            tokenBlacklistService.blacklistToken(accessToken, accessClaims.expiration());
        } catch (InvalidTokenException e) {
            log.debug("Access token already invalid, skipping blacklist");
        }
    }

    @Override
    public void endSession(List<SessionToken> tokens, UUID deviceId) {
        logout(tokens, deviceId);
    }

    @Override
    public void endAllSessions(Long userId) {
        tokenBlacklistService.invalidateUserTokens(userId);
        sessionStreamEnder.endStreams(userId, new SseEnvelope.Scope.EveryDevice());
    }
}
