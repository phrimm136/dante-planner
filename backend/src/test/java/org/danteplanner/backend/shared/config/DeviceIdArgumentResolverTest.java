package org.danteplanner.backend.shared.config;

import java.util.UUID;

import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.ServletWebRequest;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.danteplanner.backend.shared.util.CookieConstants;
import org.danteplanner.backend.shared.util.CookieUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class DeviceIdArgumentResolverTest {

    private static final UUID DEVICE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    private final DeviceIdArgumentResolver resolver =
            new DeviceIdArgumentResolver(new DeviceIdResolver(new CookieUtils(false, "", "Lax")));

    @Mock
    private NativeWebRequest webRequest;

    @Test
    void resolveArgument_WhenThereIsNoNativeRequest_Throws() throws Exception {
        lenient().when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(null);
        lenient().when(webRequest.getNativeResponse(HttpServletResponse.class)).thenReturn(new MockHttpServletResponse());

        assertThatThrownBy(() -> resolver.resolveArgument(deviceIdParameter(), null, webRequest, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("device id requested outside a servlet request");
    }

    @Test
    void resolveArgument_WhenThereIsNoNativeResponse_Throws() throws Exception {
        lenient().when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(new MockHttpServletRequest());
        lenient().when(webRequest.getNativeResponse(HttpServletResponse.class)).thenReturn(null);

        assertThatThrownBy(() -> resolver.resolveArgument(deviceIdParameter(), null, webRequest, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("device id requested outside a servlet request");
    }

    @Test
    void resolveArgument_WhenBothNativesArePresent_ReturnsTheResolvedDeviceId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(CookieConstants.DEVICE_ID, DEVICE_ID.toString()));

        Object resolved = resolver.resolveArgument(deviceIdParameter(), null,
                new ServletWebRequest(request, new MockHttpServletResponse()), null);

        assertThat(resolved).isEqualTo(DEVICE_ID);
    }

    private static MethodParameter deviceIdParameter() throws NoSuchMethodException {
        return new MethodParameter(Handler.class.getDeclaredMethod("handle", UUID.class), 0);
    }

    static class Handler {

        @SuppressWarnings("unused")
        void handle(@DeviceId UUID deviceId) {
        }
    }
}
