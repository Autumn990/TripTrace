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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AI / SSE 与公开搜图接口限流拦截器：防止恶意脚本高频刷量耗尽大模型额度或打满线程池。
 */
@Component
public class AiRateLimitInterceptor implements HandlerInterceptor {

    private static final long WINDOW_MS = 60_000L;
    private static final int MAX_BUCKETS = 20_000;
    private static final int AI_PER_MINUTE = 10;
    private static final int AI_PER_DAY = 100;
    private static final int POI_IMG_PER_MINUTE = 30;
    private static final int MEDIA_UPLOAD_PER_MINUTE = 10;

    private final ConcurrentHashMap<String, Deque<Long>> minuteBuckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DailyCounter> dailyBuckets = new ConcurrentHashMap<>();
    private final AtomicLong lastCleanupAt = new AtomicLong();

    private record DailyCounter(LocalDate day, AtomicInteger count) {}

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        if (uri == null) return true;

        String method = request.getMethod();
        boolean isPost = "POST".equalsIgnoreCase(method);
        boolean isPoiImg = uri.equals("/api/poi-image") || uri.equals("/api/info/poi-image");
        boolean isMediaUpload = isPost && uri.equals("/api/media/upload");
        // 仅对 POST 类型的生成/流式/修订/评测接口限流，避免 GET/DELETE 历史对话 CRUD 消耗 AI 配额
        boolean isAi = isPost && (uri.startsWith("/api/workspace/plan/stream")
                || uri.startsWith("/api/workspace/tweak")
                || uri.equals("/api/chat/stream")
                || uri.startsWith("/api/agent/")
                || uri.equals("/api/trips/generate")
                || uri.equals("/api/trip/generate")
                || uri.endsWith("/revise")
                || uri.equals("/api/eval/run"));
        if (!isPoiImg && !isMediaUpload && !isAi) {
            return true;
        }

        long now = System.currentTimeMillis();
        LocalDate today = LocalDate.now();
        cleanupIfDue(now, today);

        String actor = resolveActor(request);
        String prefix = isPoiImg ? "poi:" : (isMediaUpload ? "upload:" : "ai:");
        String key = prefix + actor;
        if (!minuteBuckets.containsKey(key) && minuteBuckets.size() >= MAX_BUCKETS) {
            purgeExpired(now, today);
            if (minuteBuckets.size() >= MAX_BUCKETS) {
                writeTooManyRequests(response, "请求过于频繁，请 1 分钟后再试");
                return false;
            }
        }
        int limitPerMin = isPoiImg ? POI_IMG_PER_MINUTE : (isMediaUpload ? MEDIA_UPLOAD_PER_MINUTE : AI_PER_MINUTE);
        AtomicBoolean minuteLimited = new AtomicBoolean();
        minuteBuckets.compute(key, (k, existing) -> {
            Deque<Long> bucket = existing == null ? new ArrayDeque<>() : existing;
            while (!bucket.isEmpty() && now - bucket.peekFirst() > WINDOW_MS) {
                bucket.removeFirst();
            }
            if (bucket.size() >= limitPerMin) {
                minuteLimited.set(true);
            } else {
                bucket.addLast(now);
            }
            return bucket;
        });
        if (minuteLimited.get()) {
            writeTooManyRequests(response, "请求过于频繁，请 1 分钟后再试");
            return false;
        }

        if (isAi) {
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

    private void cleanupIfDue(long now, LocalDate today) {
        long previous = lastCleanupAt.get();
        if (now - previous >= WINDOW_MS && lastCleanupAt.compareAndSet(previous, now)) {
            purgeExpired(now, today);
        }
    }

    /** Removes idle minute buckets and daily counters from prior dates. */
    private void purgeExpired(long now, LocalDate today) {
        minuteBuckets.forEach((key, ignored) -> minuteBuckets.computeIfPresent(key, (k, bucket) -> {
            while (!bucket.isEmpty() && now - bucket.peekFirst() > WINDOW_MS) {
                bucket.removeFirst();
            }
            return bucket.isEmpty() ? null : bucket;
        }));
        dailyBuckets.forEach((key, ignored) -> dailyBuckets.computeIfPresent(key,
                (k, counter) -> counter.day().isBefore(today) ? null : counter));
    }

    private String resolveActor(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            return "u:" + auth.getName();
        }
        // 不信任客户端可伪造的 X-Forwarded-For；如需在反向代理后获取真实 IP，请配置 server.forward-headers-strategy
        String ip = request.getRemoteAddr();
        return "ip:" + (ip == null || ip.isBlank() ? "unknown" : ip);
    }

    private void writeTooManyRequests(HttpServletResponse response, String message) throws Exception {
        ApiErrorWriter.write(response, 429, "TOO_MANY_REQUESTS", message);
    }
}
