package com.travel.planner.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** 行程预算与消费明细总览 VO（顶部 4 KPI + 左侧分类占比 + AA 最小转账结算 + 右侧每日消费清单）。 */
public record TripExpenseLedgerVO(
        String tripId,
        Double plannedBudget,
        BigDecimal totalExpense,
        Double budgetUsagePercent,
        Double perPersonExpense,
        Double remainingBudget,
        Integer travelersCount,
        String smartAdvice,
        List<CategoryStat> categoryBreakdown,
        List<ExpenseItemVO> expenses,
        List<SettlementVO> settlements
) {
    public TripExpenseLedgerVO(String tripId, Double plannedBudget, BigDecimal totalExpense,
                               Double budgetUsagePercent, Double perPersonExpense, Double remainingBudget,
                               Integer travelersCount, String smartAdvice,
                               List<CategoryStat> categoryBreakdown, List<ExpenseItemVO> expenses) {
        this(tripId, plannedBudget, totalExpense, budgetUsagePercent, perPersonExpense, remainingBudget,
                travelersCount, smartAdvice, categoryBreakdown, expenses, List.of());
    }

    public record CategoryStat(String category, BigDecimal amount, Double percent) { }

    public record SettlementVO(String from, String to, BigDecimal amount) { }

    public record ExpenseItemVO(
            String id,
            String tripId,
            Integer dayIndex,
            String expenseDate,
            String category,
            String title,
            BigDecimal amount,
            String note,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            String payerName,
            String splitMembers
    ) {
        public ExpenseItemVO(String id, String tripId, Integer dayIndex, String expenseDate,
                             String category, String title, BigDecimal amount, String note,
                             OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, tripId, dayIndex, expenseDate, category, title, amount, note,
                    createdAt, updatedAt, null, null);
        }
    }
}
