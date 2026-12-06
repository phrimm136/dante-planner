package org.danteplanner.backend.shared.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.exception.ProblemWriter;
import org.danteplanner.backend.shared.exception.Problems;
import org.danteplanner.backend.shared.util.LogValues;
import org.danteplanner.backend.shared.util.RequestHeaders;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

import static net.logstash.logback.argument.StructuredArguments.kv;

@Component
@RequiredArgsConstructor
@Slf4j
public class CrossOriginWriteFilter extends OncePerRequestFilter {

    static final String ERROR_CODE = "CROSS_ORIGIN_WRITE_REFUSED";

    enum WriteOrigin {
        SAFE_METHOD, ALLOWED, MISSING, FOREIGN;

        private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

        private static final String OPAQUE_ORIGIN = "null";

        static WriteOrigin of(String method, @Nullable String origin, Set<String> allowedOrigins) {
            if (SAFE_METHODS.contains(method)) {
                return SAFE_METHOD;
            }
            if (origin == null || origin.isEmpty() || OPAQUE_ORIGIN.equals(origin)) {
                return MISSING;
            }
            return allowedOrigins.contains(origin) ? ALLOWED : FOREIGN;
        }
    }

    private final FrontendProperties frontendProperties;
    private final ProblemWriter problemWriter;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getDispatcherType() == DispatcherType.ASYNC;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        @Nullable String origin = RequestHeaders.origin(request);
        WriteOrigin writeOrigin = WriteOrigin.of(request.getMethod(), origin, frontendProperties.getAllowedOrigins());
        switch (writeOrigin) {
            case SAFE_METHOD, ALLOWED -> filterChain.doFilter(request, response);
            case MISSING, FOREIGN -> reject(writeOrigin, request, response);
        }
    }

    private void reject(WriteOrigin writeOrigin, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        log.warn("Cross-origin write refused: {} {} {} {}",
                kv("reason", writeOrigin),
                kv("method", request.getMethod()),
                kv("path", LogValues.oneLine(request.getRequestURI())),
                kv("userAgent", LogValues.oneLine(RequestHeaders.userAgent(request))));
        problemWriter.write(request, response,
                Problems.fill(ProblemDetail.forStatus(HttpStatus.FORBIDDEN), ERROR_CODE,
                        "Write refused: the request did not come from an allowed origin"),
                new HttpHeaders());
    }
}
