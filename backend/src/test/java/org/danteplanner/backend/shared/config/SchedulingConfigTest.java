package org.danteplanner.backend.shared.config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.TaskManagementConfigUtils;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SchedulingConfig.class)
            .withBean(Ticking.class);

    @Test
    void scheduledMethods_WhenTheBaseAndProdPropertiesAreLoaded_AreRegistered() throws IOException {
        runner.withPropertyValues(enabledFrom("application.properties", "application-prod.properties"))
                .run(context -> assertThat(context.getBean(
                        TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME,
                        ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).hasSize(1));
    }

    @Test
    void scheduledMethods_WhenTheTestProfileIsLoaded_AreNotRegistered() throws IOException {
        runner.withPropertyValues(enabledFrom("application.properties", "application-test.properties"))
                .run(context -> assertThat(context)
                        .doesNotHaveBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME));
    }

    @Test
    void scheduledMethods_WhenTheItProfileIsLoaded_AreNotRegistered() throws IOException {
        runner.withPropertyValues(enabledFrom("application.properties", "application-it.properties"))
                .run(context -> assertThat(context)
                        .doesNotHaveBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME));
    }

    private static String[] enabledFrom(String... resources) throws IOException {
        List<String> values = new ArrayList<>();
        for (String resource : resources) {
            Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource(resource));
            String enabled = properties.getProperty(SchedulingConfig.ENABLED_PROPERTY);
            if (enabled != null) {
                values.add(SchedulingConfig.ENABLED_PROPERTY + "=" + enabled);
            }
        }
        return values.toArray(String[]::new);
    }

    static final class Ticking {

        @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.DAYS)
        void tick() {
        }
    }
}
