package org.danteplanner.backend.shared.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsProperties;
import org.springframework.boot.micrometer.metrics.autoconfigure.PropertiesMeterFilter;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HttpServerRequestsHistogramTest {

    private static final String TIMER_NAME = "http.server.requests";

    private static final List<String> PROD_PROPERTY_FILES =
            List.of("/application-prod.properties", "/application.properties");

    private static final List<Duration> SLO_BUCKETS = List.of(
            Duration.ofMillis(5), Duration.ofMillis(10), Duration.ofMillis(25), Duration.ofMillis(50),
            Duration.ofMillis(100), Duration.ofMillis(250), Duration.ofMillis(500), Duration.ofSeconds(1),
            Duration.ofMillis(2500), Duration.ofSeconds(5));

    private static final Pattern BUCKET_LE =
            Pattern.compile("^http_server_requests_seconds_bucket\\{.*le=\"([^\"]+)\".*$", Pattern.MULTILINE);

    private static Properties load(String resource) {
        Properties properties = new Properties();
        try (InputStream stream = HttpServerRequestsHistogramTest.class.getResourceAsStream(resource)) {
            assertThat(stream).as("%s is on the test classpath", resource).isNotNull();
            properties.load(stream);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return properties;
    }

    private static MetricsProperties boundMetricsProperties() {
        List<ConfigurationPropertySource> sources = PROD_PROPERTY_FILES.stream()
                .<ConfigurationPropertySource>map(file -> new MapConfigurationPropertySource(load(file)))
                .toList();
        return new Binder(sources).bind("management.metrics", MetricsProperties.class).get();
    }

    @Test
    void bind_WhenTheProdPropertiesAreRead_SetsTheTenSloBucketsAndNoPercentilesHistogram() {
        MetricsProperties.Distribution distribution = boundMetricsProperties().getDistribution();

        assertThat(distribution.getSlo().get(TIMER_NAME))
                .extracting(boundary -> boundary.getValue(Meter.Type.TIMER))
                .containsExactlyElementsOf(SLO_BUCKETS.stream().map(bucket -> (double) bucket.toNanos()).toList());
        assertThat(distribution.getPercentilesHistogram()).isEmpty();
        assertThat(distribution.getPercentiles()).isEmpty();
    }

    @Test
    void scrape_WhenTheTimerRecordsUnderTheBoundConfig_PublishesOnlyTheSloBuckets() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.config().meterFilter(new PropertiesMeterFilter(boundMetricsProperties()));

        Timer.builder(TIMER_NAME).tag("uri", "/api/planner").register(registry).record(Duration.ofMillis(30));

        Matcher bucket = BUCKET_LE.matcher(registry.scrape());
        List<String> upperBounds = bucket.results().map(match -> match.group(1)).toList();
        assertThat(upperBounds).containsExactly(
                "0.005", "0.01", "0.025", "0.05", "0.1", "0.25", "0.5", "1.0", "2.5", "5.0", "+Inf");
    }
}
