package com.travel.planner.config;

import com.travel.planner.security.AiRateLimitInterceptor;
import com.travel.planner.security.SecurityQuestionInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class WebConfigTest {
    static class ExposedRegistry extends InterceptorRegistry {
        List<Object> registrations() { return super.getInterceptors(); }
    }

    @Test
    void registersRateLimiterForWorkspacePlanStreamEndpoint() {
        WebConfig config = new WebConfig(mock(SecurityQuestionInterceptor.class), new AiRateLimitInterceptor());
        ExposedRegistry registry = new ExposedRegistry();
        config.addInterceptors(registry);
        MappedInterceptor rateLimit = (MappedInterceptor) registry.registrations().get(0);
        assertTrue(List.of(rateLimit.getPathPatterns()).contains("/api/workspace/plan/stream"),
                "actual workspace SSE route must be limited");
    }
}
