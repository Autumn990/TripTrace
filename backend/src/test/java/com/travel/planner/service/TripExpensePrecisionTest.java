package com.travel.planner.service;

import com.travel.planner.repository.TripExpenseRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TripExpensePrecisionTest {
    @Test
    void ledgerSumsMoneyAsExactDecimalRatherThanBinaryFloatingPoint() {
        var rows = List.of(
                row("0.10"), row("0.20"), row("0.01")
        );
        assertEquals(new BigDecimal("0.31"), TripExpenseService.sumAmounts(rows));
    }

    private static TripExpenseRepository.ExpenseRow row(String amount) {
        return new TripExpenseRepository.ExpenseRow("e", "t", 1, 1, "", "餐饮美食", "item",
                new BigDecimal(amount), "", null, null);
    }
}
