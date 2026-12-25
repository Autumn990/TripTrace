package com.travel.planner.security;

import com.travel.planner.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AuthServiceBanFailClosedTest {
    @Test
    void propagatesBanStatusDatabaseFailureSoJwtFilterCannotAuthorizeWrite() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenThrow(new IllegalStateException("database unavailable"));
        AuthService service = new AuthService(mock(UserRepository.class), mock(JwtUtil.class), mock(CaptchaService.class), jdbc);

        assertThrows(IllegalStateException.class, () -> service.isUserBanned("alice"));
    }
}
