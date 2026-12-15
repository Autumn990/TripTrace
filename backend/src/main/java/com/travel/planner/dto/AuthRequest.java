package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 注册 / 登录请求：用户名 + 密码。 */
public record AuthRequest(
        @NotBlank(message = "用户名不能为空") @Size(min = 3, max = 64, message = "用户名长度 3-64") String username,
        @NotBlank(message = "密码不能为空") @Size(min = 6, max = 64, message = "密码长度 6-64") String password
) {
}
