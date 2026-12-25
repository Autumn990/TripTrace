package com.travel.planner.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthAccountAttemptLimiterTest {
    @Test
    void failedAttemptsAreCountedPerNormalizedAccountUntilWindowExpiresOrSuccess() {
        AuthAccountAttemptLimiter limiter = new AuthAccountAttemptLimiter();
        for (int i = 0; i < 5; i++) limiter.recordFailure("reset", " Alice ", 5);
        assertThrows(IllegalArgumentException.class, () -> limiter.check("reset", "alice", 5));
        limiter.clear("reset", "ALICE");
        limiter.check("reset", "alice", 5);
    }
}
