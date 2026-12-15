package com.travel.planner.dto;

import java.time.OffsetDateTime;

/** 行程列表轻量摘要 VO（不含整包 plan_json，降低列表接口负载；含 travelers 供卡片展示）。 */
public record TripSummaryVO(
        String id,
        String title,
        String destination,
        int days,
        String startDate,
        Double budgetEstimate,
        String travelers,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    /** 兼容旧 8 参构造器。 */
    public TripSummaryVO(String id, String title, String destination, int days,
                         String startDate, Double budgetEstimate,
                         OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        this(id, title, destination, days, startDate, budgetEstimate, null, createdAt, updatedAt);
    }
}
