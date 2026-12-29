package com.travel.planner.controller;

import com.travel.planner.dto.AuthRequest;
import com.travel.planner.dto.AuthResponse;
import com.travel.planner.dto.RegisterRequest;
import com.travel.planner.dto.ResetPasswordRequest;
import com.travel.planner.dto.SecurityQuestionRequest;
import com.travel.planner.model.AppUser;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CaptchaService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 账号接口：图形验证码 / 注册 / 登录 / 密保设置 / 密保找回密码 / 当前用户。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final CaptchaService captchaService;

    public AuthController(AuthService authService, CaptchaService captchaService) {
        this.authService = authService;
        this.captchaService = captchaService;
    }

    /** 获取图形验证码（返回 captchaId + Base64 PNG）。 */
    @GetMapping("/captcha")
    public CaptchaService.CaptchaPayload captcha() {
        return captchaService.generate();
    }

    /** 注册（用户名 + 双次密码 + 图形验证码）。 */
    @PostMapping("/register")
    public AuthResponse register(@Valid @RequestBody RegisterRequest req) {
        return authService.register(req);
    }

    /** 登录（用户名 + 密码）。 */
    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody AuthRequest req) {
        return authService.login(req);
    }

    /** 忘记密码：按用户名查询其已设置的密保问题。 */
    @GetMapping("/security-question")
    public Map<String, Object> querySecurityQuestion(@RequestParam String username) {
        return Map.of("question", authService.getSecurityQuestion(username));
    }

    /** 已登录用户设置或更新密保问题。 */
    @PostMapping("/security-question")
    public Map<String, Object> saveSecurityQuestion(@Valid @RequestBody SecurityQuestionRequest req) {
        String username = requireAuthenticatedUsername();
        authService.setSecurityQuestion(username, req);
        return Map.of("ok", true, "securityConfigured", true, "question", req.question().trim());
    }

    /** 忘记密码：校验密保答案 + 图形验证码后重置密码。 */
    @PostMapping("/reset-password")
    public Map<String, Object> resetPassword(@Valid @RequestBody ResetPasswordRequest req) {
        authService.resetPassword(req);
        return Map.of("ok", true);
    }

    /** 已登录用户修改密码（返回新令牌，旧令牌立即失效）。 */
    @PostMapping("/change-password")
    public AuthResponse changePassword(@RequestBody Map<String, String> body) {
        String username = requireAuthenticatedUsername();
        return authService.changePassword(
                username,
                body == null ? "" : body.get("oldPassword"),
                body == null ? "" : body.get("newPassword"),
                body == null ? "" : body.get("confirmPassword")
        );
    }

    /** 主动登出：吊销当前用户会话与 JWT。 */
    @PostMapping("/logout")
    public Map<String, Object> logout() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            authService.logout(auth.getName());
        }
        return Map.of("ok", true);
    }

    /** 已登录用户自助注销账号（管理员账号除外）。 */
    @PostMapping("/delete-account")
    public Map<String, Object> deleteAccount(@RequestBody Map<String, String> body) {
        String username = requireAuthenticatedUsername();
        authService.deleteAccount(username, body == null ? "" : body.get("password"));
        return Map.of("ok", true);
    }

    /** 当前登录用户信息（含密保配置状态）。 */
    @GetMapping("/me")
    public Map<String, Object> me() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String username = (auth != null && auth.isAuthenticated()
                && !"anonymousUser".equals(auth.getPrincipal())) ? auth.getName() : null;
        if (username == null) {
            return Map.of("username", "", "authenticated", false, "securityConfigured", false);
        }
        AppUser user = authService.findUser(username).orElse(null);
        boolean configured = user != null && user.hasSecurityQuestion();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("username", username);
        out.put("authenticated", true);
        out.put("securityConfigured", configured);
        out.put("securityQuestion", configured ? user.securityQuestion() : "");
        out.put("nickname", user != null && user.nickname() != null ? user.nickname() : "");
        out.put("displayName", user != null ? user.displayName() : username);
        out.put("avatarUrl", user != null && user.avatarUrl() != null ? user.avatarUrl() : "");
        out.put("signature", user != null && user.signature() != null ? user.signature() : "");
        out.put("bio", user != null && user.bio() != null ? user.bio() : "");
        out.put("role", user != null && user.role() != null && !user.role().isBlank() ? user.role() : "USER");
        out.put("banned", authService.isUserBanned(username));
        out.put("bannedUntil", authService.getBannedUntil(username));
        return out;
    }

    private static String requireAuthenticatedUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            throw new com.travel.planner.exception.UnauthorizedException("请先登录");
        }
        return auth.getName();
    }
}
