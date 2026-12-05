package org.danteplanner.fixture.pureowner;

import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.net.URI;
import java.time.Duration;

import org.springframework.beans.TypeMismatchException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.util.StringUtils;

import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.RedisURI;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;

public final class PureOwnerFixtures {

    private PureOwnerFixtures() {
    }

    public sealed interface Built {

        record Value(Object value) implements Built {
        }

        record Missing() implements Built {
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Labelled {

        String value();
    }

    public static final class MessageReader {

        public Built decide(IOException failure) {
            return failure.getMessage() == null ? new Built.Missing() : new Built.Value(failure.getMessage());
        }
    }

    public static final class UriReader {

        public Built decide(String candidate) {
            URI uri = URI.create(candidate);
            return uri.getScheme() == null ? new Built.Missing() : new Built.Value(uri.getHost() + uri.getPort());
        }
    }

    public static final class TextChecker {

        public Built decide(String text) {
            return StringUtils.hasText(text) ? new Built.Value(text) : new Built.Missing();
        }
    }

    public static final class RangeMatcher {

        public Built decide(String range, String address) {
            return new IpAddressMatcher(range).matches(address) ? new Built.Value(address) : new Built.Missing();
        }
    }

    public static final class RequestRangeMatcher {

        public Built decide(HttpServletRequest request) {
            return new IpAddressMatcher("10.0.0.0/8").matches(request) ? new Built.Value("") : new Built.Missing();
        }
    }

    public static final class HtmlCleaner {

        public Built decide(String html) {
            return new Built.Value(Jsoup.clean(html, Safelist.none()));
        }
    }

    public static final class HtmlFetcher {

        public Built decide(String url) {
            return new Built.Value(Jsoup.connect(url));
        }
    }

    public static final class RedisUriBuilder {

        public Built decide(String host, int port, String password) {
            RedisURI.Builder uri = RedisURI.builder().withHost(host).withPort(port).withTimeout(Duration.ZERO);
            if (!password.isEmpty()) {
                uri.withPassword(password.toCharArray());
            }
            return new Built.Value(uri.build());
        }
    }

    public static final class RedisConfigurationCreator {

        public Built decide(String host, int port) {
            return new Built.Value(new RedisStandaloneConfiguration(host, port));
        }
    }

    public static final class RedisConfigurationBuilder {

        public Built decide(String host, int port, String password) {
            RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration(host, port);
            configuration.setPassword(RedisPassword.of(password));
            return new Built.Value(configuration);
        }
    }

    public static final class PoolConfigurer {

        public Built decide(HikariConfig config) {
            config.setPoolName("pool");
            config.setPassword("secret");
            return new Built.Value(config);
        }
    }

    public static final class PropertiesReader {

        public Built decide(DataSourceProperties properties) {
            return new Built.Value(properties.getUrl() + properties.getUsername() + properties.getPassword());
        }
    }

    public static final class PoolConfigCreator {

        public Built decide() {
            return new Built.Value(new HikariConfig());
        }
    }

    public static final class PoolOpener {

        public Built decide(HikariConfig config) {
            return new Built.Value(new HikariDataSource(config));
        }
    }

    public static final class CookieCreator {

        public Built decide(String name, String value) {
            return new Built.Value(new Cookie(name, value));
        }
    }

    public static final class CookieBuilder {

        public Built decide(String name, String value, String domain) {
            Cookie cookie = new Cookie(name, value);
            cookie.setDomain(domain);
            return new Built.Value(cookie);
        }
    }

    public static final class PageBuilder {

        public Built decide(int page, int size) {
            if (page < 0) {
                TypeMismatchException mismatch = new TypeMismatchException(page, int.class);
                mismatch.initPropertyName("page");
                throw mismatch;
            }
            return new Built.Value(PageRequest.of(page, size));
        }
    }

    public static final class LabelReader {

        public Built decide(Class<?> type) {
            Labelled label = type.getAnnotation(Labelled.class);
            return label == null ? new Built.Missing() : new Built.Value(label.value());
        }
    }
}
