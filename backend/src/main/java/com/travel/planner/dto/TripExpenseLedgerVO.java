package com.travel.planner.dto;

import java.time.OffsetDateTime;
import java.util.List;

/** 行程预算与消费明细总览 VO（顶部 4 KPI + 左侧分类占比 + 右侧每日消费清单）。 */
public record TripExpenseLedgerVO(
        String tripId,
        Double plannedBudget,
        Double totalExpense,
        Double budgetUsagePercent,
        Double perPersonExpense,
        Double remainingBudget,
        Integer travelersCount,
        String smartAdvice,
        List<CategoryStat> categoryBreakdown,
        List<ExpenseItemVO> expenses
) {
    public record CategoryStat(
            String category,
            Double amount,
            Double percent
    ) {
    }

    public record ExpenseItemVO(
            String id,
            String tripId,
            Integer dayIndex,
            String expenseDate,
            String category,
            String title,
            Double amount,
            String note,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
    }
}
