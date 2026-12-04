package org.danteplanner.backend.support;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.sse.StreamSessionProvider;
import org.danteplanner.backend.shared.sse.StreamSessionProvider.PresentedTokens;
import org.danteplanner.backend.shared.sse.StreamSessionProvider.StreamSessionOutcome;

import static org.assertj.core.api.Assertions.assertThat;

public interface StreamSessionsContract {

    StreamSessionProvider sessions();

    Long freshUserId();

    String issueAccess(Long userId);

    String issueExpiredAccess(Long userId);

    String issueRefresh(Long userId);

    String rotate(String refreshToken);

    void logOutBrowser(String accessToken, String refreshToken);

    void logOutEveryDevice(Long userId);

    private StreamSessionOutcome sessionOf(PresentedTokens presented) {
        return sessions().sessionOf(presented);
    }

    @Test
    default void sessionOf_WhenNoTokenIsPresented_AnswersLive() {
        assertThat(sessionOf(new PresentedTokens.NoToken())).isEqualTo(StreamSessionOutcome.LIVE);
    }

    @Test
    default void sessionOf_WhenTheAccessTokenIsLive_AnswersLive() {
        Long user = freshUserId();

        assertThat(sessionOf(new PresentedTokens.Both(issueAccess(user), issueRefresh(user))))
                .isEqualTo(StreamSessionOutcome.LIVE);
    }

    @Test
    default void sessionOf_WhenTheAccessTokensBrowserLoggedOut_AnswersRevoked() {
        Long user = freshUserId();
        String access = issueAccess(user);
        logOutBrowser(access, issueRefresh(user));

        assertThat(sessionOf(new PresentedTokens.AccessOnly(access))).isEqualTo(StreamSessionOutcome.REVOKED);
    }

    @Test
    default void sessionOf_WhenAnotherBrowserLoggedOut_AnswersLive() {
        Long user = freshUserId();
        String access = issueAccess(user);
        String refresh = issueRefresh(user);
        logOutBrowser(issueAccess(freshUserId()), issueRefresh(user));

        assertThat(sessionOf(new PresentedTokens.Both(access, refresh))).isEqualTo(StreamSessionOutcome.LIVE);
    }

    @Test
    default void sessionOf_WhenTheAccessTokenWasIssuedBeforeALogoutOfEveryDevice_AnswersRevoked() {
        Long user = freshUserId();
        String access = issueAccess(user);
        logOutEveryDevice(user);

        assertThat(sessionOf(new PresentedTokens.AccessOnly(access))).isEqualTo(StreamSessionOutcome.REVOKED);
    }

    @Test
    default void sessionOf_WhenBothArePresentedAndTheAccessTokenIsReadable_TheAccessTokenAnswers() {
        Long user = freshUserId();
        String access = issueAccess(user);
        logOutBrowser(access, issueRefresh(user));

        assertThat(sessionOf(new PresentedTokens.Both(access, issueRefresh(user))))
                .isEqualTo(StreamSessionOutcome.REVOKED);
    }

    @Test
    default void sessionOf_WhenTheAccessTokenIsLiveAndAnotherTabLoggedItsFamilyOut_TheAccessTokenAnswersLive() {
        Long user = freshUserId();
        String firstTabs = rotate(issueRefresh(user));
        String current = rotate(firstTabs);
        String thisTabsAccess = issueAccess(user);
        logOutBrowser(issueAccess(user), current);

        assertThat(sessionOf(new PresentedTokens.Both(thisTabsAccess, firstTabs)))
                .isEqualTo(StreamSessionOutcome.LIVE);
    }

    @Test
    default void sessionOf_WhenTheRefreshTokensFamilyWasLoggedOutAfterItRotated_AnswersRevoked() {
        Long user = freshUserId();
        String presented = issueRefresh(user);
        String successor = rotate(presented);
        logOutBrowser(issueAccess(user), successor);

        assertThat(sessionOf(new PresentedTokens.Both(issueExpiredAccess(user), presented)))
                .isEqualTo(StreamSessionOutcome.REVOKED);
    }

    @Test
    default void sessionOf_WhenTheRefreshTokenWasIssuedBeforeALogoutOfEveryDevice_AnswersRevoked() {
        Long user = freshUserId();
        String refresh = issueRefresh(user);
        logOutEveryDevice(user);

        assertThat(sessionOf(new PresentedTokens.RefreshOnly(refresh))).isEqualTo(StreamSessionOutcome.REVOKED);
    }

    @Test
    default void sessionOf_WhenTheAccessTokenExpiredAndTheFamilyIsLive_AnswersLive() {
        Long user = freshUserId();

        assertThat(sessionOf(new PresentedTokens.Both(issueExpiredAccess(user), issueRefresh(user))))
                .isEqualTo(StreamSessionOutcome.LIVE);
    }

    @Test
    default void sessionOf_WhenTheRefreshTokenWasRotatedAndTheFamilyIsLive_AnswersLive() {
        Long user = freshUserId();
        String presented = issueRefresh(user);
        rotate(presented);

        assertThat(sessionOf(new PresentedTokens.Both(issueExpiredAccess(user), presented)))
                .isEqualTo(StreamSessionOutcome.LIVE);
        assertThat(sessionOf(new PresentedTokens.RefreshOnly(presented))).isEqualTo(StreamSessionOutcome.LIVE);
    }

    @Test
    default void sessionOf_WhenNeitherTokenCanBeRead_AnswersLive() {
        assertThat(sessionOf(new PresentedTokens.Both("not-a-token", "not-a-token either")))
                .isEqualTo(StreamSessionOutcome.LIVE);
    }
}
