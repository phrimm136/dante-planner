package org.danteplanner.backend.support;

import java.util.concurrent.atomic.AtomicLong;

import org.danteplanner.backend.shared.sse.StreamSessionProvider;

class FakeStreamSessionsContractTest implements StreamSessionsContract {

    private final FakeStreamSessions sessions = new FakeStreamSessions();
    private final AtomicLong userIds = new AtomicLong();

    @Override
    public StreamSessionProvider sessions() {
        return sessions;
    }

    @Override
    public Long freshUserId() {
        return userIds.incrementAndGet();
    }

    @Override
    public String issueAccess(Long userId) {
        return sessions.issueAccess(userId);
    }

    @Override
    public String issueExpiredAccess(Long userId) {
        return sessions.issueExpiredAccess(userId);
    }

    @Override
    public String issueRefresh(Long userId) {
        return sessions.issueRefresh(userId);
    }

    @Override
    public String rotate(String refreshToken) {
        return sessions.rotate(refreshToken);
    }

    @Override
    public void logOutBrowser(String accessToken, String refreshToken) {
        sessions.logOutBrowser(accessToken, refreshToken);
    }

    @Override
    public void logOutEveryDevice(Long userId) {
        sessions.logOutEveryDevice(userId);
    }
}
