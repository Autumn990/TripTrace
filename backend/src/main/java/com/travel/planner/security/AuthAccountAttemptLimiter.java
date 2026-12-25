package com.travel.planner.security;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Bounded in-process account-level failure limiter; IP-level limiting is applied separately. */
@Component
public class AuthAccountAttemptLimiter {
    private static final long WINDOW_MS = 10 * 60_000L;
    private static final int MAX_ACCOUNTS = 20_000;
    private final Map<String, Window> attempts = new HashMap<>();

    private record Window(long startedAt, int failures) { }

    public synchronized void check(String operation, String account, int limit) {
        String key = key(operation, account);
        Window window = attempts.get(key);
        if (window == null) return;
        if (System.currentTimeMillis() - window.startedAt() >= WINDOW_MS) {
            attempts.remove(key);
            return;
        }
        if (window.failures() >= limit) {
            throw new IllegalArgumentException("尝试次数过多，请稍后重试");
        }
    }

    public synchronized void recordFailure(String operation, String account, int limit) {
        recordAttempt(operation, account, limit);
    }

    public synchronized void recordAttempt(String operation, String account, int limit) {
        String key = key(operation, account);
        long now = System.currentTimeMillis();
        Window window = attempts.get(key);
        if (window != null && now - window.startedAt() < WINDOW_MS && window.failures() >= limit) {
            throw new IllegalArgumentException("尝试次数过多，请稍后重试");
        }
        if (window == null || now - window.startedAt() >= WINDOW_MS) {
            if (window == null && attempts.size() >= MAX_ACCOUNTS) {
                attempts.entrySet().removeIf(e -> now - e.getValue().startedAt() >= WINDOW_MS);
                if (attempts.size() >= MAX_ACCOUNTS) {
                    throw new IllegalArgumentException("尝试次数过多，请稍后重试");
                }
            }
            attempts.put(key, new Window(now, 1));
        } else {
            attempts.put(key, new Window(window.startedAt(), window.failures() + 1));
        }
    }

    public synchronized void clear(String operation, String account) {
        attempts.remove(key(operation, account));
    }

    private static String key(String operation, String account) {
        String normalized = account == null ? "" : account.trim().toLowerCase(Locale.ROOT);
        return operation + ":" + normalized;
    }
}
