package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripUpdateRequest;
import com.travel.planner.exception.ConcurrentTripUpdateException;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class TripServiceUpdateConcurrencyTest {
    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }

    @Test
    void staleRevisionIsRejectedBeforeWritingTripOrRevision() {
        TripRepository trips = mock(TripRepository.class);
        AuthService auth = mock(AuthService.class);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("alice", "n/a", List.of()));
        when(auth.userId("alice")).thenReturn(7L);
        TripPlan current = new TripPlan("Current", "杭州", 1, "1人", 0d, "", List.of(), null, List.of());
        when(trips.lockOwnedForUpdate("t-1", 7L)).thenReturn(Optional.of(current));
        when(trips.maxVersion("t-1")).thenReturn(4);
        TripService service = new TripService(mock(ChatClientFactory.class), mock(RagService.class),
                new TripStore(10), trips, new CurrentUser(), auth, mock(ValidationService.class), null);

        assertThrows(ConcurrentTripUpdateException.class, () -> service.updateOwned("t-1",
                new TripUpdateRequest(current, "stale edit", true, 3)));
        verify(trips, never()).applyRevision(anyString(), any());
        verify(trips, never()).saveRevision(anyString(), anyInt(), any(), anyString());
    }
}
