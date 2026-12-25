package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TripStoreClaimTest {
    @Test
    void guestTripCanOnlyBeTakenOnce() {
        TripStore store = new TripStore(10);
        String id = store.save(new TripPlan("T", "杭州", 1, "1人", 0d, "", List.of(), null, List.of()));
        assertTrue(store.take(id).isPresent());
        assertFalse(store.take(id).isPresent());
    }
}
