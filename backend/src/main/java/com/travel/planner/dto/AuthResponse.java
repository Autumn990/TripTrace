package com.travel.planner.dto;

/** 登录 / 注册成功响应：JWT + 用户名 + 是否已设置密保。 */
public record AuthResponse(String token, String username, boolean securityConfigured) {
    public AuthResponse(String token, String username) {
        this(token, username, false);
    }
}
