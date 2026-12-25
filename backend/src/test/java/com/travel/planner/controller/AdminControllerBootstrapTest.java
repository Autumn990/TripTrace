package com.travel.planner.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.service.DestinationService;
import com.travel.planner.service.KnowledgeService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AdminControllerBootstrapTest {
    @Test
    void doesNotPromoteExistingUserToAdminAtStartup() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("admin")).thenReturn(Optional.of(mock(AppUser.class)));
        AdminController controller = controller(jdbc, users);

        controller.initAdminAndDestinations();

        verify(jdbc, never()).update(startsWith("UPDATE app_user SET role"));
    }

    @Test
    void doesNotCreateAdminWhenBootstrapPasswordIsNotConfigured() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("admin")).thenReturn(Optional.empty());
        AdminController controller = controller(jdbc, users);

        controller.initAdminAndDestinations();

        verify(jdbc, never()).update(startsWith("INSERT INTO app_user"), any(), any());
    }

    @Test
    void createsAdminWithConfiguredBootstrapSecretOnlyWhenMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("admin")).thenReturn(Optional.empty());
        AdminController controller = controller(jdbc, users);
        ReflectionTestUtils.setField(controller, "bootstrapPassword", "provided-secret");

        controller.initAdminAndDestinations();

        verify(jdbc).update(startsWith("INSERT INTO app_user"), eq("admin"), argThat(hash ->
                hash instanceof String value && value.startsWith("$2a$") && !value.equals("provided-secret")));
    }
    private static AdminController controller(JdbcTemplate jdbc, UserRepository users) {
        AdminController controller = new AdminController(jdbc, mock(CurrentUser.class), users,
                mock(DestinationService.class), mock(KnowledgeService.class), new ObjectMapper());
        ReflectionTestUtils.setField(controller, "bootstrapPassword", "");
        return controller;
    }
}
