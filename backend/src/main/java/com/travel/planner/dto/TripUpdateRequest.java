package com.travel.planner.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 行程手动编辑请求（支持增删改活动节点、拖拽重排、调整时间与单项费用）。
 * recalculateBudget 为 true（默认）时，服务端将按条目费用与分类明细自动重算预算汇总。
 */
public record TripUpdateRequest(
        @NotNull(message = "行程内容不能为空")
        TripPlan plan,
        @Size(max = 200, message = "修改备注不能超过 200 个字符")
        String note,
        Boolean recalculateBudget,
        Integer expectedVersion
) {
    public TripUpdateRequest(TripPlan plan, String note, Boolean recalculateBudget) {
        this(plan, note, recalculateBudget, null);
    }
    public boolean shouldRecalculateBudget() {
        return recalculateBudget == null || recalculateBudget;
    }
}
