package org.danteplanner.backend.auth.controller;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.auth.oauth.OAuthStateService.OAuthStateCheck;
import org.danteplanner.backend.auth.oauth.OAuthStateService.OAuthTransaction;

import static org.assertj.core.api.Assertions.assertThat;

class AuthControllerCallbackTest {

    private static final OAuthTransaction TRANSACTION = new OAuthTransaction("state-1", "verifier", "/return");

    private static final OAuthStateCheck OPENED = new OAuthStateCheck.Opened(TRANSACTION);

    @Test
    void of_WhenTheProviderReportsAnError_IsProviderRefused() {
        assertThat(AuthController.Callback.of("code", "state-1", "access_denied", OPENED))
                .isInstanceOf(AuthController.Callback.ProviderRefused.class);
    }

    @Test
    void of_WhenTheCodeIsBlank_IsProviderRefused() {
        assertThat(AuthController.Callback.of(" ", "state-1", null, OPENED))
                .isInstanceOf(AuthController.Callback.ProviderRefused.class);
    }

    @Test
    void of_WhenTheStateIsAbsent_IsProviderRefused() {
        assertThat(AuthController.Callback.of("code", null, null, OPENED))
                .isInstanceOf(AuthController.Callback.ProviderRefused.class);
    }

    @Test
    void of_WhenNoTransactionCookieArrived_IsUnverified() {
        assertThat(AuthController.Callback.of("code", "state-1", null, new OAuthStateCheck.Missing()))
                .isInstanceOf(AuthController.Callback.Unverified.class);
    }

    @Test
    void of_WhenTheStatesDiffer_IsUnverified() {
        assertThat(AuthController.Callback.of("code", "state-2", null, OPENED))
                .isInstanceOf(AuthController.Callback.Unverified.class);
    }

    @Test
    void of_WhenTheTransactionCookieCannotBeOpened_CarriesTheRejection() {
        OAuthStateCheck.Rejected rejected = new OAuthStateCheck.Rejected("TAMPERED", "bad tag");

        assertThat(AuthController.Callback.of("code", "state-1", null, rejected))
                .isEqualTo(new AuthController.Callback.UnreadableTransaction(rejected));
    }

    @Test
    void of_WhenTheStatesMatch_SignsInWithTheCodeAndTransaction() {
        assertThat(AuthController.Callback.of("code", "state-1", null, OPENED))
                .isEqualTo(new AuthController.Callback.SignIn("code", TRANSACTION));
    }
}
