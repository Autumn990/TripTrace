package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 注册请求：用户名 + 两次密码 + 图形验证码。 */
public record RegisterRequest(
        @NotBlank(message = "用户名不能为空") @Size(min = 3, max = 64, message = "用户名长度 3-64") String username,
        @NotBlank(message = "密码不能为空") @Size(min = 6, max = 64, message = "密码长度 6-64") String password,
        @NotBlank(message = "请再次输入确认密码") String confirmPassword,
        @NotBlank(message = "缺少验证码标识") String captchaId,
        @NotBlank(message = "请输入图形验证码") String captchaCode
) {
}
