package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 忘记密码（密保找回重置密码）请求。 */
public record ResetPasswordRequest(
        @NotBlank(message = "用户名不能为空") String username,
        @NotBlank(message = "请输入密保答案") String securityAnswer,
        @NotBlank(message = "新密码不能为空") @Size(min = 6, max = 64, message = "新密码长度 6-64") String newPassword,
        @NotBlank(message = "请再次输入确认密码") String confirmPassword,
        @NotBlank(message = "缺少验证码标识") String captchaId,
        @NotBlank(message = "请输入图形验证码") String captchaCode
) {
}
