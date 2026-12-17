package com.travel.planner.controller;

import com.travel.planner.dto.TripExpenseLedgerVO;
import com.travel.planner.dto.TripExpenseRequest;
import com.travel.planner.service.TripExpenseService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 行程预算明细与每日消费记账接口（实时重算 KPI 与分类占比）。 */
@RestController
@RequestMapping("/api/trips/{tripId}/expenses")
public class TripExpenseController {

    private final TripExpenseService expenseService;

    public TripExpenseController(TripExpenseService expenseService) {
        this.expenseService = expenseService;
    }

    @GetMapping
    public TripExpenseLedgerVO list(@PathVariable String tripId) {
        return expenseService.getLedger(tripId);
    }

    @PostMapping
    public TripExpenseLedgerVO create(@PathVariable String tripId,
                                      @Valid @RequestBody TripExpenseRequest req) {
        return expenseService.addExpense(tripId, req);
    }

    @PutMapping("/{expenseId}")
    public TripExpenseLedgerVO update(@PathVariable String tripId,
                                      @PathVariable String expenseId,
                                      @Valid @RequestBody TripExpenseRequest req) {
        return expenseService.updateExpense(tripId, expenseId, req);
    }

    @DeleteMapping("/{expenseId}")
    public TripExpenseLedgerVO delete(@PathVariable String tripId,
                                      @PathVariable String expenseId) {
        return expenseService.deleteExpense(tripId, expenseId);
    }
}
