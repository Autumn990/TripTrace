package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 对话式修改行程请求。 */
public record ReviseRequest(
        @NotBlank(message = "修改指令不能为空")
        @Size(max = 2000, message = "修改指令不能超过 2000 个字符")
        String instruction,
        String model
) {
    public ReviseRequest {
        model = (model == null || model.isBlank()) ? "auto" : model.trim().toLowerCase();
    }
}
