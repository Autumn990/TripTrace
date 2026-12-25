package com.travel.planner.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Limits unauthenticated account endpoints using the socket peer address (never client-supplied XFF). */
@Component
public class AuthRateLimitInterceptor implements HandlerInterceptor {
    private static final long WINDOW_MS = 10 * 60_000L;
    private static final int MAX_BUCKETS = 20_000;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    private record Bucket(long startedAt, int count) {}

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String path = request.getRequestURI();
        int limit = limit(path, request.getMethod());
        if (limit == 0 || "OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
        String peer = request.getRemoteAddr();
        if (peer == null || peer.isBlank()) peer = "unknown";
        long now = System.currentTimeMillis();
        String key = path + "|" + peer;
        if (!buckets.containsKey(key) && buckets.size() >= MAX_BUCKETS) {
            buckets.entrySet().removeIf(e -> now - e.getValue().startedAt() >= WINDOW_MS);
            if (buckets.size() >= MAX_BUCKETS) {
                writeLimited(response);
                return false;
            }
        }
        AtomicBoolean denied = new AtomicBoolean();
        buckets.compute(key, (ignored, current) -> {
            if (current == null || now - current.startedAt() >= WINDOW_MS) return new Bucket(now, 1);
            if (current.count() >= limit) {
                denied.set(true);
                return current;
            }
            return new Bucket(current.startedAt(), current.count() + 1);
        });
        if (buckets.size() > MAX_BUCKETS) {
            buckets.entrySet().removeIf(e -> now - e.getValue().startedAt() >= WINDOW_MS);
        }
        if (denied.get()) {
            writeLimited(response);
            return false;
        }
        return true;
    }

    private static void writeLimited(HttpServletResponse response) throws java.io.IOException {
        response.setStatus(429);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"请求过于频繁，请稍后重试\",\"error\":\"请求过于频繁，请稍后重试\"}");
    }

    private static int limit(String path, String method) {
        if ("POST".equalsIgnoreCase(method) && "/api/auth/login".equals(path)) return 10;
        if ("POST".equalsIgnoreCase(method) && "/api/auth/register".equals(path)) return 10;
        if ("POST".equalsIgnoreCase(method) && "/api/auth/security-question".equals(path)) return 10;
        if ("POST".equalsIgnoreCase(method) && "/api/auth/change-password".equals(path)) return 10;
        if ("POST".equalsIgnoreCase(method) && "/api/auth/delete-account".equals(path)) return 5;
        if ("POST".equalsIgnoreCase(method) && "/api/auth/reset-password".equals(path)) return 5;
        if ("GET".equalsIgnoreCase(method) && "/api/auth/security-question".equals(path)) return 10;
        if ("GET".equalsIgnoreCase(method) && "/api/auth/captcha".equals(path)) return 20;
        return 0;
    }
}
