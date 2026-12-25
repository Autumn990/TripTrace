package com.travel.planner.repository;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TripExpenseInitializationTest {
    @Test
    void initializationIsAnAtomicCompareAndSet() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TripExpenseRepository repository = new TripExpenseRepository(jdbc);
        when(jdbc.update(contains("expenses_initialized = TRUE"), eq("trip-1"))).thenReturn(1, 0);

        assertTrue(repository.claimInitialization("trip-1"));
        assertFalse(repository.claimInitialization("trip-1"));
        verify(jdbc, org.mockito.Mockito.times(2)).update(contains("expenses_initialized = FALSE"), eq("trip-1"));
    }
}

