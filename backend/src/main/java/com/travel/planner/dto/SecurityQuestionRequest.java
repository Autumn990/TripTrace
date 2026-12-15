package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 设置或更新密保问题请求。 */
public record SecurityQuestionRequest(
        @NotBlank(message = "密保问题不能为空") @Size(max = 200, message = "密保问题不能超过 200 字") String question,
        @NotBlank(message = "密保答案不能为空") @Size(max = 120, message = "密保答案不能超过 120 字") String answer
) {
}
