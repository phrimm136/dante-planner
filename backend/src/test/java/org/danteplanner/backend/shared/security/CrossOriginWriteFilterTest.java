package org.danteplanner.backend.shared.security;

import java.util.Arrays;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;

import ch.qos.logback.classic.Level;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.exception.ProblemWriter;
import org.danteplanner.backend.shared.security.CrossOriginWriteFilter.WriteOrigin;
import org.danteplanner.backend.support.LogCapture;
import org.danteplanner.backend.support.TestJsonMappers;

import static org.assertj.core.api.Assertions.assertThat;

class CrossOriginWriteFilterTest {

    private static final String SPA = "https://dante-planner.com";
    private static final Set<String> ALLOWED = Set.of(SPA);
    private static final String PATH = "/api/planner/md/1";

    private final CrossOriginWriteFilter filter = new CrossOriginWriteFilter(
            new FrontendProperties(SPA), new ProblemWriter(TestJsonMappers.springDefaults()));

    private static MockHttpServletRequest request(String method, String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, PATH);
        request.setDispatcherType(DispatcherType.REQUEST);
        if (origin != null) {
            request.addHeader(HttpHeaders.ORIGIN, origin);
        }
        return request;
    }

    @Nested
    class Decision {

        @ParameterizedTest
        @ValueSource(strings = {"GET", "HEAD", "OPTIONS"})
        void of_WhenTheMethodIsSafe_IsSafeMethodWhateverTheOrigin(String method) {
            for (String origin : Arrays.asList(null, "", "null", SPA, "https://evil.dante-planner.com")) {
                assertThat(WriteOrigin.of(method, origin, ALLOWED)).as(origin).isEqualTo(WriteOrigin.SAFE_METHOD);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
        void of_WhenAWriteCarriesTheAllowedOrigin_IsAllowed(String method) {
            assertThat(WriteOrigin.of(method, SPA, ALLOWED)).isEqualTo(WriteOrigin.ALLOWED);
        }

        @ParameterizedTest
        @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
        void of_WhenAWriteCarriesAnotherOrigin_IsForeign(String method) {
            for (String origin : new String[]{
                    "https://evil.dante-planner.com",
                    "https://api.dante-planner.com",
                    "https://dante-planner.com/",
                    "http://dante-planner.com",
                    "https://dante-planner.com:8443",
                    "https://dante-planner.com.evil.example"}) {
                assertThat(WriteOrigin.of(method, origin, ALLOWED)).as(origin).isEqualTo(WriteOrigin.FOREIGN);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
        void of_WhenAWriteCarriesNoUsableOrigin_IsMissing(String method) {
            for (String origin : Arrays.asList(null, "", "null")) {
                assertThat(WriteOrigin.of(method, origin, ALLOWED)).as(origin).isEqualTo(WriteOrigin.MISSING);
            }
        }
    }

    @Nested
    class Filter {

        @Test
        void write_WhenRefused_Answers403WithTheCodeAndReachesNoHandler() throws Exception {
            for (String origin : Arrays.asList(null, "https://evil.dante-planner.com")) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                MockFilterChain chain = new MockFilterChain();

                filter.doFilter(request("POST", origin), response, chain);

                assertThat(response.getStatus()).as(origin).isEqualTo(HttpServletResponse.SC_FORBIDDEN);
                assertThat(chain.getRequest()).as(origin).isNull();
                assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                assertThat((String) JsonPath.read(response.getContentAsString(), "$.code"))
                        .isEqualTo("CROSS_ORIGIN_WRITE_REFUSED");
            }
        }

        @Test
        void write_WhenTheOriginIsAllowed_ReachesTheHandler() throws Exception {
            MockHttpServletRequest request = request("DELETE", SPA);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request, response, chain);

            assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
            assertThat(chain.getRequest()).isSameAs(request);
        }

        @Test
        void safeRead_WhenNoOriginIsSent_ReachesTheHandler() throws Exception {
            MockHttpServletRequest request = request("GET", null);
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request, new MockHttpServletResponse(), chain);

            assertThat(chain.getRequest()).isSameAs(request);
        }

        @Test
        void asyncDispatch_WhenTheOriginIsMissing_IsNotFiltered() throws Exception {
            MockHttpServletRequest request = request("POST", null);
            request.setDispatcherType(DispatcherType.ASYNC);
            MockFilterChain chain = new MockFilterChain();

            filter.doFilter(request, new MockHttpServletResponse(), chain);

            assertThat(chain.getRequest()).isSameAs(request);
        }

        @Test
        void response_WhenTheFilterHasRun_CarriesNoSetCookie() throws Exception {
            for (MockHttpServletRequest request : new MockHttpServletRequest[]{
                    request("GET", null), request("POST", SPA), request("POST", null),
                    request("POST", "https://evil.dante-planner.com")}) {
                MockHttpServletResponse response = new MockHttpServletResponse();

                filter.doFilter(request, response, new MockFilterChain());

                assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).as(request.getMethod()).isEmpty();
                assertThat(response.getCookies()).isEmpty();
            }
        }
    }

    @Nested
    class RejectionLog {

        private static final String USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64)";

        private String rejectionLine(MockHttpServletRequest request, String userAgent) throws Exception {
            request.addHeader(HttpHeaders.USER_AGENT, userAgent);
            try (LogCapture log = LogCapture.onThisThread(CrossOriginWriteFilter.class)) {
                filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
                assertThat(log.at(Level.WARN)).hasSize(1);
                return log.at(Level.WARN).getFirst().getFormattedMessage();
            }
        }

        @Test
        void write_WhenTheOriginIsMissing_LogsMissing() throws Exception {
            assertThat(rejectionLine(request("PUT", null), USER_AGENT)).isEqualTo(
                    "Cross-origin write refused: reason=MISSING method=PUT path=" + PATH + " userAgent=" + USER_AGENT);
        }

        @Test
        void write_WhenTheOriginIsForeign_LogsForeign() throws Exception {
            assertThat(rejectionLine(request("POST", "https://evil.dante-planner.com"), USER_AGENT))
                    .contains("reason=FOREIGN");
        }

        @Test
        void write_WhenTheUserAgentCarriesLineBreaks_LogsOneLine() throws Exception {
            assertThat(rejectionLine(request("POST", null), "agent\r\nforged"))
                    .endsWith("userAgent=agent__forged")
                    .doesNotContain("\n");
        }
    }
}
