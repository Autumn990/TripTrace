package com.travel.planner.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthRateLimitInterceptorTest {
    @Test
    void limitsLoginBySocketPeerAndDoesNotTrustForwardedHeader() throws Exception {
        AuthRateLimitInterceptor interceptor = new AuthRateLimitInterceptor();
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest request = request("198.51.100.5");
            request.addHeader("X-Forwarded-For", "spoofed-" + i);
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }
        MockHttpServletResponse limited = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request("198.51.100.5"), limited, new Object()));
        assertEquals(429, limited.getStatus());
    }

    private static MockHttpServletRequest request(String remote) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr(remote);
        return request;
    }
}
