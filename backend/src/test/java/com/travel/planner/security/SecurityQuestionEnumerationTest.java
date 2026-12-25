package com.travel.planner.security;

import com.travel.planner.model.AppUser;
import com.travel.planner.repository.UserRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SecurityQuestionEnumerationTest {
    @Test
    void publicQuestionLookupUsesSameErrorForUnknownAndUnconfiguredAccounts() {
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("missing")).thenReturn(Optional.empty());
        when(users.findByUsername("plain")).thenReturn(Optional.of(new AppUser(2, "plain", "hash", "USER")));
        AuthService service = new AuthService(users, mock(JwtUtil.class), mock(CaptchaService.class));

        String unknown = assertThrows(IllegalArgumentException.class,
                () -> service.getSecurityQuestion("missing")).getMessage();
        String unconfigured = assertThrows(IllegalArgumentException.class,
                () -> service.getSecurityQuestion("plain")).getMessage();
        assertEquals(unconfigured, unknown);
    }
}
