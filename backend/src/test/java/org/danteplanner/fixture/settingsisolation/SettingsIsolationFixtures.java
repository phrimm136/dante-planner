package org.danteplanner.fixture.settingsisolation;

import org.springframework.transaction.annotation.Transactional;

public final class SettingsIsolationFixtures {

    private SettingsIsolationFixtures() {
    }

    public static class DefaultIsolationSettings {

        @Transactional
        public Long preferencesOf(Long userId) {
            return createDefaultSettings(userId);
        }

        private Long createDefaultSettings(Long userId) {
            return userId;
        }
    }
}
