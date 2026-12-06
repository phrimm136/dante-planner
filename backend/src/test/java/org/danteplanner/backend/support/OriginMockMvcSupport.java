package org.danteplanner.backend.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import org.danteplanner.backend.shared.config.FrontendProperties;

public final class OriginMockMvcSupport {

    private static final String ORIGINS_PROPERTY = "cors.allowed-origins";

    public static final String ALLOWED_ORIGIN = allowedOriginOfTheTestProfiles();

    private OriginMockMvcSupport() {
    }

    public static RequestPostProcessor withAllowedOrigin() {
        return (MockHttpServletRequest request) -> {
            request.addHeader(HttpHeaders.ORIGIN, ALLOWED_ORIGIN);
            return request;
        };
    }

    private static String allowedOriginOfTheTestProfiles() {
        String test = allowedOrigins("application-test.properties");
        String it = allowedOrigins("application-it.properties");
        if (!test.equals(it)) {
            throw new IllegalStateException(ORIGINS_PROPERTY + " differs between the test (" + test
                    + ") and it (" + it + ") profiles, so one helper cannot send the allowed origin to both");
        }
        return new FrontendProperties(test).getUrl();
    }

    private static String allowedOrigins(String resource) {
        Properties properties = new Properties();
        try (InputStream in = OriginMockMvcSupport.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is not on the test classpath");
            }
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String origins = properties.getProperty(ORIGINS_PROPERTY);
        if (origins == null) {
            throw new IllegalStateException(resource + " does not define " + ORIGINS_PROPERTY);
        }
        return origins;
    }
}
