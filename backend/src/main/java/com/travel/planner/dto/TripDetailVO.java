package com.travel.planner.dto;

import java.time.OffsetDateTime;
import java.util.List;

/** 行程详情标准 VO（统一游客临时行程与登录持久化行程详情契约）。 */
public record TripDetailVO(
        String id,
        Integer version,
        boolean persisted,
        String shareToken,
        boolean canEdit,
        TripPlan plan,
        List<String> warnings,
        boolean degraded,
        String raw,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
