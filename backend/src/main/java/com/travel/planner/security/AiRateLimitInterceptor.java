package com.travel.planner.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI / SSE 与公开搜图接口限流拦截器：防止恶意脚本高频刷量耗尽大模型额度或打满线程池。
 */
@Component
public class AiRateLimitInterceptor implements HandlerInterceptor {

    private static final long WINDOW_MS = 60_000L;
    private static final int AI_PER_MINUTE = 10;
    private static final int AI_PER_DAY = 100;
    private static final int POI_IMG_PER_MINUTE = 30;

    private final ConcurrentHashMap<String, Deque<Long>> minuteBuckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DailyCounter> dailyBuckets = new ConcurrentHashMap<>();

    private record DailyCounter(LocalDate day, AtomicInteger count) {}

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        if (uri == null) return true;

        boolean isPoiImg = uri.equals("/api/poi-image") || uri.equals("/api/info/poi-image");
        boolean isAi = uri.startsWith("/api/workspace/plan-stream")
                || uri.startsWith("/api/chat/")
                || uri.startsWith("/api/agent/");
        if (!isPoiImg && !isAi) {
            return true;
        }

        String actor = resolveActor(request);
        String key = (isPoiImg ? "poi:" : "ai:") + actor;
        int limitPerMin = isPoiImg ? POI_IMG_PER_MINUTE : AI_PER_MINUTE;

        long now = System.currentTimeMillis();
        Deque<Long> q = minuteBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > WINDOW_MS) {
                q.removeFirst();
            }
            if (q.size() >= limitPerMin) {
                writeTooManyRequests(response, "请求过于频繁，请 1 分钟后再试");
                return false;
            }
            q.addLast(now);
        }

        if (isAi) {
            LocalDate today = LocalDate.now();
            DailyCounter counter = dailyBuckets.compute(key, (k, existing) -> {
                if (existing == null || !existing.day().equals(today)) {
                    return new DailyCounter(today, new AtomicInteger(0));
                }
                return existing;
            });
            if (counter.count().incrementAndGet() > AI_PER_DAY) {
                writeTooManyRequests(response, "今日 AI 规划调用额度已达上限，请明日再试");
                return false;
            }
        }
        return true;
    }

    private String resolveActor(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            return "u:" + auth.getName();
        }
        String xff = request.getHeader("X-Forwarded-For");
        String ip = (xff != null && !xff.isBlank()) ? xff.split(",")[0].trim() : request.getRemoteAddr();
        return "ip:" + (ip == null ? "unknown" : ip);
    }

    private void writeTooManyRequests(HttpServletResponse response, String message) throws Exception {
        response.setStatus(429);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"TOO_MANY_REQUESTS\",\"error\":\"" + message + "\"}");
    }
}
