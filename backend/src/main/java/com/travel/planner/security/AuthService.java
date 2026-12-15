package com.travel.planner.security;

import com.travel.planner.dto.AuthRequest;
import com.travel.planner.dto.AuthResponse;
import com.travel.planner.dto.RegisterRequest;
import com.travel.planner.dto.ResetPasswordRequest;
import com.travel.planner.dto.SecurityQuestionRequest;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 账号注册（含图形验证码 + 双密码校验）/ 登录 / 密保设置 / 密保找回密码。 */
@Service
public class AuthService {

    private final UserRepository users;
    private final JwtUtil jwt;
    private final CaptchaService captchaService;
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    /** 已完成密保设置的用户名缓存（密保不支持清空，一旦配置即永久为真，消除拦截器每次请求查库）。 */
    private final Set<String> securityConfiguredUsers = ConcurrentHashMap.newKeySet();

    @org.springframework.beans.factory.annotation.Autowired
    public AuthService(UserRepository users, JwtUtil jwt, CaptchaService captchaService, JdbcTemplate jdbc) {
        this.users = users;
        this.jwt = jwt;
        this.captchaService = captchaService;
        this.jdbc = jdbc;
    }

    public AuthService(UserRepository users, JwtUtil jwt, CaptchaService captchaService) {
        this(users, jwt, captchaService, null);
    }

    /** 注册新用户：校验两次密码一致 + 图形验证码 + 用户名唯一，初始未配置密保。 */
    public AuthResponse register(RegisterRequest req) {
        String username = req.username().trim();
        if (!req.password().equals(req.confirmPassword())) {
            throw new IllegalArgumentException("两次输入的密码不一致");
        }
        captchaService.verifyOrThrow(req.captchaId(), req.captchaCode());
        if (users.existsByUsername(username)) {
            throw new IllegalArgumentException("用户名已存在");
        }
        users.insert(username, encoder.encode(req.password()));
        return new AuthResponse(jwt.generate(username, "USER"), username, false);
    }

    /** 兼容旧两参调用（保留给内部测试/扩展）。 */
    public AuthResponse register(AuthRequest req) {
        String username = req.username().trim();
        if (users.existsByUsername(username)) {
            throw new IllegalArgumentException("用户名已存在");
        }
        users.insert(username, encoder.encode(req.password()));
        return new AuthResponse(jwt.generate(username, "USER"), username, false);
    }

    /** 登录：验证密码并返回是否已配置密保。 */
    public AuthResponse login(AuthRequest req) {
        AppUser user = users.findByUsername(req.username().trim())
                .orElseThrow(() -> new IllegalArgumentException("用户名或密码错误"));
        if (!encoder.matches(req.password(), user.passwordHash())) {
            throw new IllegalArgumentException("用户名或密码错误");
        }
        try {
            var row = jdbc.queryForMap("SELECT COALESCE(status, 'ACTIVE') AS status, banned_until FROM app_user WHERE id = ?", user.id());
            if ("BANNED".equalsIgnoreCase(String.valueOf(row.get("status")))) {
                Object untilObj = row.get("banned_until");
                if (untilObj != null) {
                    java.time.Instant until = ((java.sql.Timestamp) untilObj).toInstant();
                    if (!until.isAfter(java.time.Instant.now())) {
                        jdbc.update("UPDATE app_user SET status = 'ACTIVE', banned_until = NULL WHERE id = ?", user.id());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        String token = jwt.generate(user.username(), user.role());
        registerSession(user.username(), token);
        return new AuthResponse(token, user.username(), user.hasSecurityQuestion());
    }

    private final java.util.concurrent.ConcurrentHashMap<String, java.util.Deque<String>> activeSessions = new java.util.concurrent.ConcurrentHashMap<>();

    public void registerSession(String username, String token) {
        if (username == null || token == null) return;
        java.util.Deque<String> deque = activeSessions.computeIfAbsent(username, k -> new java.util.ArrayDeque<>());
        synchronized (deque) {
            while (deque.size() >= 2) {
                deque.removeFirst();
            }
            deque.addLast(token);
        }
    }

    public boolean isSessionActive(String username, String token) {
        if (username == null || token == null) return false;
        java.util.Deque<String> deque = activeSessions.get(username);
        if (deque == null) {
            return true;
        }
        synchronized (deque) {
            return deque.contains(token);
        }
    }

    public boolean isUserBanned(String username) {
        if (username == null || username.isBlank() || jdbc == null) return false;
        try {
            var rows = jdbc.queryForList(
                    "SELECT COALESCE(status, 'ACTIVE') AS status, banned_until FROM app_user WHERE username = ?",
                    username.trim());
            if (rows.isEmpty()) return false;
            var row = rows.get(0);
            if (!"BANNED".equalsIgnoreCase(String.valueOf(row.get("status")))) {
                return false;
            }
            Object untilObj = row.get("banned_until");
            if (untilObj == null) {
                return true;
            }
            java.time.Instant until = ((java.sql.Timestamp) untilObj).toInstant();
            if (until.isAfter(java.time.Instant.now())) {
                return true;
            }
            jdbc.update("UPDATE app_user SET status = 'ACTIVE', banned_until = NULL WHERE username = ?", username.trim());
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    public String getBannedUntil(String username) {
        if (username == null || username.isBlank() || jdbc == null) return null;
        try {
            var rows = jdbc.queryForList(
                    "SELECT COALESCE(status, 'ACTIVE') AS status, banned_until FROM app_user WHERE username = ?",
                    username.trim());
            if (rows.isEmpty()) return null;
            var row = rows.get(0);
            if (!"BANNED".equalsIgnoreCase(String.valueOf(row.get("status")))) {
                return null;
            }
            Object untilObj = row.get("banned_until");
            if (untilObj == null) {
                return null;
            }
            java.time.Instant until = ((java.sql.Timestamp) untilObj).toInstant();
            if (until.isAfter(java.time.Instant.now())) {
                return until.atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString();
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 查询指定用户的状态（含是否已设置密保及题干）。 */
    public Optional<AppUser> findUser(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return users.findByUsername(username.trim());
    }

    /** 是否已设置密保问题（命中缓存直接返回，未命中时查库并缓存已配置状态）。 */
    public boolean isSecurityConfigured(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        String key = username.trim();
        if (securityConfiguredUsers.contains(key)) {
            return true;
        }
        boolean configured;
        try {
            configured = users.hasSecurityQuestion(key);
        } catch (NullPointerException e) {
            // 兼容单元测试中只覆写 findByUsername 的 stub UserRepository(null)
            configured = findUser(key).map(AppUser::hasSecurityQuestion).orElse(false);
        }
        if (configured) {
            securityConfiguredUsers.add(key);
        }
        return configured;
    }

    /** 设置/更新密保问题与答案（答案规范化后 BCrypt 加密存储）。 */
    public void setSecurityQuestion(String username, SecurityQuestionRequest req) {
        String q = req.question().trim();
        String a = normalizeAnswer(req.answer());
        if (q.isEmpty() || a.isEmpty()) {
            throw new IllegalArgumentException("密保问题和答案不能为空");
        }
        users.updateSecurityQuestion(username, q, encoder.encode(a));
        if (username != null && !username.isBlank()) {
            securityConfiguredUsers.add(username.trim());
        }
    }

    /** 忘记密码第一步：查询用户已设置的密保问题。 */
    public String getSecurityQuestion(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("请先填写用户名");
        }
        AppUser user = users.findByUsername(username.trim())
                .orElseThrow(() -> new IllegalArgumentException("该账号不存在"));
        if (!user.hasSecurityQuestion()) {
            throw new IllegalArgumentException("该账号尚未设置密保问题，无法通过密保找回");
        }
        return user.securityQuestion();
    }

    /** 忘记密码第二步：校验新密码一致 + 图形验证码 + 密保答案后重置密码。 */
    public void resetPassword(ResetPasswordRequest req) {
        if (!req.newPassword().equals(req.confirmPassword())) {
            throw new IllegalArgumentException("两次输入的新密码不一致");
        }
        captchaService.verifyOrThrow(req.captchaId(), req.captchaCode());
        AppUser user = users.findByUsername(req.username().trim())
                .orElseThrow(() -> new IllegalArgumentException("该账号不存在"));
        if (!user.hasSecurityQuestion()) {
            throw new IllegalArgumentException("该账号尚未设置密保问题，无法重置密码");
        }
        if (!encoder.matches(normalizeAnswer(req.securityAnswer()), user.securityAnswerHash())) {
            throw new IllegalArgumentException("密保答案不正确");
        }
        users.updatePassword(user.username(), encoder.encode(req.newPassword()));
    }

    /** 按用户名查 ID，供仓库层绑定 owner。 */
    public long userId(String username) {
        return users.findByUsername(username)
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"))
                .id();
    }

    private static String normalizeAnswer(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }
}
