package com.travel.planner.dto;

import java.util.List;

/** 免登录只读分享行程 JSON 契约。 */
public record TripShareVO(
        String title,
        String destination,
        Integer days,
        TripPlan plan,
        List<String> warnings,
        boolean degraded
) {
}
