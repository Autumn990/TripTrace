package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** ReAct Agent 文本转结构化行程请求。 */
public record AgentToTripRequest(
        @Size(max = 1000, message = "规划目标不能超过 1000 个字符")
        String goal,
        @NotBlank(message = "规划内容不能为空")
        @Size(max = 30000, message = "规划内容过长")
        String content,
        String model
) {
    public AgentToTripRequest {
        goal = goal == null ? "" : goal.trim();
        model = (model == null || model.isBlank()) ? "auto" : model.trim().toLowerCase();
    }
}
