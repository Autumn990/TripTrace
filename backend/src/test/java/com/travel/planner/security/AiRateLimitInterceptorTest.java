package com.travel.planner.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiRateLimitInterceptorTest {
    @Test
    void workspacePlanStreamIsSubjectToAiMinuteLimit() throws Exception {
        AiRateLimitInterceptor interceptor = new AiRateLimitInterceptor();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/workspace/plan/stream");
        request.setRemoteAddr("192.0.2.10");
        try {
            for (int i = 0; i < 10; i++) {
                assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
            }
            MockHttpServletResponse limited = new MockHttpServletResponse();
            assertFalse(interceptor.preHandle(request, limited, new Object()));
            assertEquals(429, limited.getStatus());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void expiredActorBucketsAreRemoved() throws Exception {
        AiRateLimitInterceptor interceptor = new AiRateLimitInterceptor();
        for (int i = 1; i <= 3; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/workspace/plan/stream");
            request.setRemoteAddr("192.0.2." + i);
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }

        Method cleanup = AiRateLimitInterceptor.class.getDeclaredMethod("purgeExpired", long.class, LocalDate.class);
        cleanup.setAccessible(true);
        cleanup.invoke(interceptor, System.currentTimeMillis() + 61_000L, LocalDate.now().plusDays(1));

        assertEquals(0, map(interceptor, "minuteBuckets").size());
        assertEquals(0, map(interceptor, "dailyBuckets").size());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> map(AiRateLimitInterceptor interceptor, String name) throws Exception {
        Field field = AiRateLimitInterceptor.class.getDeclaredField(name);
        field.setAccessible(true);
        return (ConcurrentHashMap<String, ?>) field.get(interceptor);
    }
}
