package org.danteplanner.backend.auth.security;

import java.util.concurrent.atomic.AtomicLong;

import org.danteplanner.backend.support.IssuedTokenStreamSessions;
import org.danteplanner.backend.support.RecordingRefreshRotation;
import org.danteplanner.backend.support.RecordingTokenBlacklist;
import org.danteplanner.backend.support.TestJwt;

class AccessTokenStreamSessionProviderTest extends IssuedTokenStreamSessions {

    private static final AtomicLong USER_IDS = new AtomicLong(100L);

    AccessTokenStreamSessionProviderTest() {
        super(recording());
    }

    private static Tokens recording() {
        TestJwt jwt = new TestJwt();
        RecordingTokenBlacklist blacklist = new RecordingTokenBlacklist(jwt.clock());
        return new Tokens(jwt, blacklist, new RecordingRefreshRotation(jwt, blacklist));
    }

    @Override
    public Long freshUserId() {
        return USER_IDS.getAndIncrement();
    }
}
