package org.danteplanner.backend.auth.security;

import lombok.RequiredArgsConstructor;
import org.danteplanner.backend.auth.exception.InvalidTokenException;
import org.danteplanner.backend.auth.token.AccessClaims;
import org.danteplanner.backend.auth.token.RefreshClaims;
import org.danteplanner.backend.auth.token.RevocationOutcome;
import org.danteplanner.backend.auth.token.TokenBlacklistService;
import org.danteplanner.backend.auth.token.TokenValidator;
import org.danteplanner.backend.shared.sse.StreamSessionProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AccessTokenStreamSessionProvider implements StreamSessionProvider {

    private final TokenValidator tokenValidator;
    private final AccessTokenAuthenticator accessTokenAuthenticator;
    private final TokenBlacklistService tokenBlacklistService;

    private sealed interface Readable {

        record Access(String token, AccessClaims claims) implements Readable {
        }

        record Refresh(RefreshClaims claims) implements Readable {
        }

        record Unreadable() implements Readable {
        }
    }

    @Override
    public StreamSessionOutcome sessionOf(PresentedTokens presented) {
        return switch (readable(presented)) {
            case Readable.Access access -> outcomeOf(accessTokenAuthenticator.revocationOf(access.token(), access.claims()));
            case Readable.Refresh refresh -> outcomeOf(refreshRevocationOf(refresh.claims()));
            case Readable.Unreadable unreadable -> StreamSessionOutcome.LIVE;
        };
    }

    private RevocationOutcome refreshRevocationOf(RefreshClaims claims) {
        return switch (tokenBlacklistService.invalidationCheck(claims.userId(), claims.issuedAt().getTime())) {
            case REVOKED -> RevocationOutcome.REVOKED;
            case CLEAR, SKIPPED -> tokenBlacklistService.familyRevocationCheck(claims.lineage().familyId());
        };
    }

    private static StreamSessionOutcome outcomeOf(RevocationOutcome revocation) {
        return switch (revocation) {
            case REVOKED -> StreamSessionOutcome.REVOKED;
            case CLEAR, SKIPPED -> StreamSessionOutcome.LIVE;
        };
    }

    private Readable readable(PresentedTokens presented) {
        return switch (presented) {
            case PresentedTokens.NoToken none -> new Readable.Unreadable();
            case PresentedTokens.AccessOnly access -> access(access.accessToken(), new Readable.Unreadable());
            case PresentedTokens.RefreshOnly refresh -> refresh(refresh.refreshToken());
            case PresentedTokens.Both both -> access(both.accessToken(), refresh(both.refreshToken()));
        };
    }

    private Readable access(String token, Readable otherwise) {
        try {
            return new Readable.Access(token, tokenValidator.validateAccessToken(token));
        } catch (InvalidTokenException invalid) {
            return otherwise;
        }
    }

    private Readable refresh(String token) {
        try {
            return new Readable.Refresh(tokenValidator.validateRefreshToken(token));
        } catch (InvalidTokenException invalid) {
            return new Readable.Unreadable();
        }
    }
}
