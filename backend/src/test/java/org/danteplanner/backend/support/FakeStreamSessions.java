package org.danteplanner.backend.support;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.danteplanner.backend.shared.sse.StreamSessionProvider;

public class FakeStreamSessions implements StreamSessionProvider {

    private record Minted(String kind, long userId, String family, long issued, String state) {
    }

    private long clock;
    private final Map<String, Minted> minted = new HashMap<>();
    private final Set<String> loggedOutTokens = new HashSet<>();
    private final Set<String> loggedOutFamilies = new HashSet<>();
    private final Map<Long, Long> everyDeviceLoggedOutAt = new HashMap<>();

    public String issueAccess(Long userId) {
        return mint("access", userId, "", "live");
    }

    public String issueExpiredAccess(Long userId) {
        return mint("access", userId, "", "expired");
    }

    public String issueRefresh(Long userId) {
        return mint("refresh", userId, UUID.randomUUID().toString(), "live");
    }

    public String rotate(String refreshToken) {
        Minted presented = minted.get(refreshToken);
        return mint("refresh", presented.userId(), presented.family(), "live");
    }

    public void logOutBrowser(String accessToken, String refreshToken) {
        loggedOutTokens.add(accessToken);
        loggedOutTokens.add(refreshToken);
        loggedOutFamilies.add(minted.get(refreshToken).family());
    }

    public void logOutEveryDevice(Long userId) {
        everyDeviceLoggedOutAt.put(userId, ++clock);
    }

    @Override
    public StreamSessionOutcome sessionOf(PresentedTokens presented) {
        return switch (presented) {
            case PresentedTokens.NoToken none -> StreamSessionOutcome.LIVE;
            case PresentedTokens.AccessOnly access -> accessAnswer(access.accessToken(), StreamSessionOutcome.LIVE);
            case PresentedTokens.RefreshOnly refresh -> refreshAnswer(refresh.refreshToken());
            case PresentedTokens.Both both -> accessAnswer(both.accessToken(), refreshAnswer(both.refreshToken()));
        };
    }

    private StreamSessionOutcome accessAnswer(String token, StreamSessionOutcome unreadable) {
        Minted access = minted.get(token);
        if (access == null || !access.kind().equals("access") || access.state().equals("expired")) {
            return unreadable;
        }
        return loggedOutTokens.contains(token) || loggedOutEverywhere(access)
                ? StreamSessionOutcome.REVOKED
                : StreamSessionOutcome.LIVE;
    }

    private StreamSessionOutcome refreshAnswer(String token) {
        Minted refresh = minted.get(token);
        if (refresh == null || !refresh.kind().equals("refresh")) {
            return StreamSessionOutcome.LIVE;
        }
        return loggedOutFamilies.contains(refresh.family()) || loggedOutEverywhere(refresh)
                ? StreamSessionOutcome.REVOKED
                : StreamSessionOutcome.LIVE;
    }

    private boolean loggedOutEverywhere(Minted token) {
        Long at = everyDeviceLoggedOutAt.get(token.userId());
        return at != null && token.issued() < at;
    }

    private String mint(String kind, Long userId, String family, String state) {
        long issued = ++clock;
        String token = String.join("|", kind, userId.toString(), family, Long.toString(issued), state);
        minted.put(token, new Minted(kind, userId, family, issued, state));
        return token;
    }
}
