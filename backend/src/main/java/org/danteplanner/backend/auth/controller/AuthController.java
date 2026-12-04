package org.danteplanner.backend.auth.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.ArrayList;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.danteplanner.backend.user.api.SessionEndHandler.SessionToken;
import org.danteplanner.backend.shared.restriction.RestrictionExempt;
import org.danteplanner.backend.shared.config.DeviceId;
import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.config.LoginRedirect;
import org.danteplanner.backend.shared.config.JwtProperties;
import org.danteplanner.backend.shared.config.OAuthProperties;
import org.danteplanner.backend.shared.ratelimit.RateLimitPolicy;
import org.danteplanner.backend.user.api.dto.UserResponse;
import org.danteplanner.backend.auth.service.AuthenticationService;
import org.danteplanner.backend.auth.service.AuthenticationService.AuthResult;
import org.danteplanner.backend.auth.service.SessionRevocationService;
import org.danteplanner.backend.auth.oauth.OAuthProviderRegistry;
import org.danteplanner.backend.auth.oauth.OAuthStateService;
import org.danteplanner.backend.auth.oauth.OAuthStateService.OAuthStateCheck;
import org.danteplanner.backend.auth.oauth.OAuthStateService.OAuthTransaction;
import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.shared.util.CookieConstants;
import org.danteplanner.backend.shared.util.CookieUtils;
import org.danteplanner.backend.shared.ratelimit.RateLimitDenial;
import org.danteplanner.backend.shared.ratelimit.RateLimitExempt;
import org.danteplanner.backend.shared.ratelimit.RateLimited;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Slf4j
public class AuthController {

    private final AuthenticationService authService;
    private final SessionRevocationService sessionRevocationService;
    private final OAuthProperties oAuthProperties;
    private final CookieUtils cookieUtils;
    private final JwtProperties jwtProperties;
    private final OAuthStateService oAuthStateService;
    private final OAuthProviderRegistry providerRegistry;
    private final FrontendProperties frontendProperties;

    /**
     * The PKCE {@code code_verifier} stays server-side inside the encrypted cookie (INV5).
     *
     * @param returnTo the SPA URL the user started from, redirected back to after login; honored
     *                 only if its origin is allowlisted (open-redirect guard), else the default origin
     */
    @RateLimitExempt
    @GetMapping("/google/start")
    public ResponseEntity<Void> googleStart(
            @RequestParam(required = false) @Nullable String returnTo,
            HttpServletResponse response) {
        String state = oAuthStateService.generateState();
        String codeVerifier = oAuthStateService.generateCodeVerifier();
        String codeChallenge = oAuthStateService.generateCodeChallenge(codeVerifier);

        String safeReturnTo = frontendProperties.resolveReturnTo(returnTo);
        String oauthTx = oAuthStateService.seal(state, codeVerifier, safeReturnTo);
        cookieUtils.setCookie(
                response,
                CookieConstants.OAUTH_TX,
                oauthTx,
                OAuthStateService.OAUTH_TX_EXPIRY_SECONDS
        );

        String authorizationUrl = providerRegistry.getProvider("google")
                .buildAuthorizationUrl(state, codeChallenge);
        return redirect(authorizationUrl);
    }

    /**
     * The {@code csrf} cookie is ensured by {@link org.danteplanner.backend.shared.security.CsrfDoubleSubmitFilter}
     * on this GET response.
     */
    @RateLimited(value = RateLimitPolicy.AUTH, denial = RateLimitDenial.REDIRECT_LOGIN)
    @GetMapping("/google/callback")
    public ResponseEntity<Void> googleCallback(
            @RequestParam(required = false) @Nullable String code,
            @RequestParam(required = false) @Nullable String state,
            @RequestParam(required = false) @Nullable String error,
            HttpServletRequest request,
            HttpServletResponse response) {

        cookieUtils.clearCookie(response, CookieConstants.OAUTH_TX);

        try {
            OAuthStateCheck stateCheck = cookieUtils.getCookieValue(request, CookieConstants.OAUTH_TX)
                    .fold(oAuthStateService::open, OAuthStateCheck.Missing::new);
            return switch (Callback.of(code, state, error, stateCheck)) {
                case Callback.ProviderRefused refused -> redirect(frontendProperties.getUrl() + LoginRedirect.ERROR);
                case Callback.Unverified unverified -> rejectedCallback();
                case Callback.UnreadableTransaction(OAuthStateCheck.Rejected rejected) -> {
                    log.warn("oauth_tx open rejected [{}]: {}", rejected.failure(), rejected.detail());
                    yield rejectedCallback();
                }
                case Callback.SignIn(String grantedCode, OAuthTransaction transaction) -> {
                    AuthResult result = authService.authenticateWithOAuth(
                            "google",
                            grantedCode,
                            oAuthProperties.google().redirectUri(),
                            transaction.codeVerifier()
                    );

                    setAuthCookies(response, result);

                    yield redirect(transaction.returnTo());
                }
            };
        } catch (Exception e) {
            io.sentry.Sentry.captureException(e);
            log.warn("OAuth callback failed: {}", e.getMessage());
            return redirect(frontendProperties.getUrl() + LoginRedirect.ERROR);
        }
    }

    @RateLimited(value = RateLimitPolicy.AUTH, denial = RateLimitDenial.REDIRECT_LOGIN)
    @RestrictionExempt(reason = "authentication")
    @PostMapping("/apple/callback")
    public ResponseEntity<UserResponse> appleCallback() {
        return ResponseEntity.badRequest().build();
    }

    @RateLimitExempt
    @GetMapping("/me")
    public ResponseEntity<UserResponse> getCurrentUser(Viewer viewer) {
        return switch (viewer) {
            case Viewer.Guest guest -> ResponseEntity.noContent().build();
            case Viewer.Member member -> ResponseEntity.ok(authService.currentUser(member.userId()));
        };
    }

    @RateLimitExempt
    @RestrictionExempt(reason = "authentication")
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response,
            @DeviceId UUID deviceId) {
        sessionRevocationService.logout(sessionTokens(request), deviceId);

        cookieUtils.clearAuthCookies(response);

        return ResponseEntity.noContent().build();
    }

    @RateLimitExempt
    @RestrictionExempt(reason = "authentication")
    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(Viewer.Member member, HttpServletRequest request,
            HttpServletResponse response) {
        sessionRevocationService.logoutAll(member.userId(), sessionTokens(request));

        cookieUtils.clearAuthCookies(response);

        return ResponseEntity.noContent().build();
    }

    sealed interface Callback {

        record SignIn(String code, OAuthTransaction transaction) implements Callback {
        }

        record ProviderRefused() implements Callback {
        }

        record Unverified() implements Callback {
        }

        record UnreadableTransaction(OAuthStateCheck.Rejected rejected) implements Callback {
        }

        static Callback of(@Nullable String code, @Nullable String state, @Nullable String error,
                OAuthStateCheck stateCheck) {
            if (error != null || code == null || code.isBlank() || state == null) {
                return new ProviderRefused();
            }
            return switch (stateCheck) {
                case OAuthStateCheck.Opened opened -> statesMatch(opened.transaction().state(), state)
                        ? new SignIn(code, opened.transaction())
                        : new Unverified();
                case OAuthStateCheck.Missing missing -> new Unverified();
                case OAuthStateCheck.Rejected rejected -> new UnreadableTransaction(rejected);
            };
        }
    }

    private List<SessionToken> sessionTokens(HttpServletRequest request) {
        List<SessionToken> tokens = new ArrayList<>();
        cookieUtils.getCookieValue(request, CookieConstants.ACCESS_TOKEN)
                .ifSome(token -> tokens.add(new SessionToken.Access(token)));
        cookieUtils.getCookieValue(request, CookieConstants.REFRESH_TOKEN)
                .ifSome(token -> tokens.add(new SessionToken.Refresh(token)));
        return List.copyOf(tokens);
    }

    private ResponseEntity<Void> rejectedCallback() {
        log.warn("OAuth callback rejected: oauth_tx absent/expired/tampered or state mismatch");
        return redirect(frontendProperties.getUrl() + LoginRedirect.ERROR);
    }

    /**
     * Constant-time comparison of the {@code oauth_tx} state against the query state.
     */
    private static boolean statesMatch(String txState, String queryState) {
        return MessageDigest.isEqual(
                txState.getBytes(StandardCharsets.UTF_8),
                queryState.getBytes(StandardCharsets.UTF_8)
        );
    }

    private ResponseEntity<Void> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(location))
                .build();
    }

    private void setAuthCookies(HttpServletResponse response, AuthResult result) {
        int cookieExpiry = jwtProperties.getCookieExpirySeconds();
        cookieUtils.setCookie(
                response,
                CookieConstants.ACCESS_TOKEN,
                result.accessToken(),
                cookieExpiry
        );
        cookieUtils.setCookie(
                response,
                CookieConstants.REFRESH_TOKEN,
                result.refreshToken(),
                cookieExpiry
        );
    }
}
