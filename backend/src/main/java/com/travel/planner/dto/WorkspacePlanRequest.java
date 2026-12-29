package com.travel.planner.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * AI 智能规划工作台流式请求（左栏对话 + 右栏结构化草案实时同步）。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WorkspacePlanRequest(
        @Size(max = 64, message = "会话 ID 长度不能超过 64")
        String conversationId,
        @Size(max = 48, message = "草案 ID 长度不能超过 48")
        String draftId,
        @Size(max = 48, message = "来源行程 ID 长度不能超过 48")
        String sourceTripId,
        @NotBlank(message = "请输入你的旅行需求或修改想法")
        @Size(max = 2000, message = "单次输入不能超过 2000 字")
        String message,
        Preferences preferences
) {
    public WorkspacePlanRequest {
        if (conversationId == null || conversationId.isBlank()) {
            conversationId = "ws-" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        } else {
            conversationId = conversationId.trim();
        }
        draftId = (draftId == null || draftId.isBlank()) ? null : draftId.trim();
        sourceTripId = (sourceTripId == null || sourceTripId.isBlank()) ? null : sourceTripId.trim();
        message = message == null ? null : message.trim();
    }

    /** 顶部轻量偏好条参数（全部可选，缺省由自然语言推断）。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Preferences(
            String origin,
            String destination,
            Integer days,
            String travelers,
            Double budget,
            String startDate,
            String pace,
            List<String> interests
    ) {
        /** 兼容旧 7 参构造器（未传出发地时为 null）。 */
        public Preferences(String destination, Integer days, String travelers, Double budget,
                           String startDate, String pace, List<String> interests) {
            this(null, destination, days, travelers, budget, startDate, pace, interests);
        }
    }
}
