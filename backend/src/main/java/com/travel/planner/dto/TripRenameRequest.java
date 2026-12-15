package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 行程重命名请求。 */
public record TripRenameRequest(
        @NotBlank(message = "行程名称不能为空")
        @Size(max = 255, message = "行程名称不能超过 255 个字符")
        String title
) {
}
