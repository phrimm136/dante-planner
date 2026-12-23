package org.danteplanner.backend.shared.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Configuration
@ConditionalOnProperty(name = SchedulingConfig.ENABLED_PROPERTY, havingValue = "true", matchIfMissing = true)
@EnableScheduling
public class SchedulingConfig {

    public static final String ENABLED_PROPERTY = "scheduling.enabled";
}
