package org.danteplanner.backend.shared.sse;

import org.danteplanner.backend.shared.failure.CommandOutcome;
import org.danteplanner.backend.shared.failure.Option;

public interface StreamSessionProvider {

    StreamSessionOutcome sessionOf(PresentedTokens presented);

    enum StreamSessionOutcome implements CommandOutcome {
        LIVE,
        REVOKED
    }

    sealed interface PresentedTokens {

        record NoToken() implements PresentedTokens {
        }

        record AccessOnly(String accessToken) implements PresentedTokens {
        }

        record RefreshOnly(String refreshToken) implements PresentedTokens {
        }

        record Both(String accessToken, String refreshToken) implements PresentedTokens {
        }

        static PresentedTokens of(Option<String> accessToken, Option<String> refreshToken) {
            return switch (accessToken) {
                case Option.Some<String> access -> refreshToken.<PresentedTokens>fold(
                        refresh -> new Both(access.value(), refresh), () -> new AccessOnly(access.value()));
                case Option.None<String> noAccess ->
                        refreshToken.<PresentedTokens>fold(RefreshOnly::new, NoToken::new);
            };
        }
    }
}
