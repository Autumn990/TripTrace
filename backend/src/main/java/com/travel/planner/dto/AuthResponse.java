package com.travel.planner.dto;

/** 登录 / 注册成功响应：JWT + 用户名 + 是否已设置密保 + 角色。 */
public record AuthResponse(String token, String username, boolean securityConfigured, String role) {
    public AuthResponse(String token, String username) {
        this(token, username, false, "USER");
    }

    public AuthResponse(String token, String username, boolean securityConfigured) {
        this(token, username, securityConfigured, "USER");
    }
}
