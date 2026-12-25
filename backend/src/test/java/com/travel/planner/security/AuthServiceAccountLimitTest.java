package com.travel.planner.security;

import com.travel.planner.dto.AuthRequest;
import com.travel.planner.dto.ResetPasswordRequest;
import com.travel.planner.repository.UserRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AuthServiceAccountLimitTest {
    @Test
    void unknownAccountLoginAttemptsAreLimitedEvenAcrossRemoteAddresses() {
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("nobody")).thenReturn(Optional.empty());
        AuthService service = new AuthService(users, mock(JwtUtil.class), mock(CaptchaService.class), null,
                new AuthAccountAttemptLimiter());
        AuthRequest attempt = new AuthRequest("nobody", "bad-password");

        for (int i = 0; i < 10; i++) {
            assertEquals("用户名或密码错误", assertThrows(IllegalArgumentException.class,
                    () -> service.login(attempt)).getMessage());
        }
        assertEquals("尝试次数过多，请稍后重试", assertThrows(IllegalArgumentException.class,
                () -> service.login(attempt)).getMessage());
        verify(users, times(10)).findByUsername("nobody");
    }

    @Test
    void recoveryFailuresAreLimitedPerAccount() {
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("nobody")).thenReturn(Optional.empty());
        CaptchaService captcha = mock(CaptchaService.class);
        AuthService service = new AuthService(users, mock(JwtUtil.class), captcha, null,
                new AuthAccountAttemptLimiter());
        ResetPasswordRequest request = new ResetPasswordRequest("nobody", "wrong", "newpass1", "newpass1", "id", "code");

        for (int i = 0; i < 5; i++) assertThrows(IllegalArgumentException.class, () -> service.resetPassword(request));
        assertEquals("尝试次数过多，请稍后重试", assertThrows(IllegalArgumentException.class,
                () -> service.resetPassword(request)).getMessage());
        verify(captcha, times(5)).verifyOrThrow("id", "code");
    }
}
