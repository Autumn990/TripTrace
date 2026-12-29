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
    private final AuthAccountAttemptLimiter accountAttemptLimiter;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    /** 已完成密保设置的用户名缓存（密保不支持清空，一旦配置即永久为真，消除拦截器每次请求查库）。 */
    private static final String SECURITY_RECOVERY_UNAVAILABLE = "无法通过密保找回，请检查信息后重试";
    private static final Set<String> RESERVED_USERNAMES = Set.of("admin", "root", "system", "superadmin");
    private final Set<String> securityConfiguredUsers = ConcurrentHashMap.newKeySet();

    /** 单次窄列查询的鉴权快照（不读取 avatar_url 等大字段）。 */
    public record AuthSnapshot(int tokenVersion, String role, boolean banned) {}

    @org.springframework.beans.factory.annotation.Autowired
    public AuthService(UserRepository users, JwtUtil jwt, CaptchaService captchaService, JdbcTemplate jdbc,
                       AuthAccountAttemptLimiter accountAttemptLimiter) {
        this.users = users;
        this.jwt = jwt;
        this.captchaService = captchaService;
        this.jdbc = jdbc;
        this.accountAttemptLimiter = accountAttemptLimiter;
    }

    public AuthService(UserRepository users, JwtUtil jwt, CaptchaService captchaService, JdbcTemplate jdbc) {
        this(users, jwt, captchaService, jdbc, new AuthAccountAttemptLimiter());
    }

    public AuthService(UserRepository users, JwtUtil jwt, CaptchaService captchaService) {
        this(users, jwt, captchaService, null, new AuthAccountAttemptLimiter());
    }

    /** 注册新用户：校验两次密码一致 + 图形验证码 + 保留名 + 用户名唯一，初始未配置密保。 */
    public AuthResponse register(RegisterRequest req) {
        String username = req.username().trim();
        if (RESERVED_USERNAMES.contains(username.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("该用户名已被系统保留，请更换其他用户名");
        }
        if (!req.password().equals(req.confirmPassword())) {
            throw new IllegalArgumentException("两次输入的密码不一致");
        }
        captchaService.verifyOrThrow(req.captchaId(), req.captchaCode());
        if (users.existsByUsername(username)) {
            throw new IllegalArgumentException("用户名已存在");
        }
        users.insert(username, encoder.encode(req.password()));
        String token = jwt.generate(username, "USER", 0);
        registerSession(username, token);
        return new AuthResponse(token, username, false, "USER");
    }

    /** 兼容旧两参调用（保留给内部测试/扩展）。 */
    public AuthResponse register(AuthRequest req) {
        String username = req.username().trim();
        if (RESERVED_USERNAMES.contains(username.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("该用户名已被系统保留，请更换其他用户名");
        }
        if (users.existsByUsername(username)) {
            throw new IllegalArgumentException("用户名已存在");
        }
        users.insert(username, encoder.encode(req.password()));
        String token = jwt.generate(username, "USER", 0);
        registerSession(username, token);
        return new AuthResponse(token, username, false, "USER");
    }

    /** 主动登出：递增 token_version 并立即吊销当前用户的所有活跃会话。 */
    public void logout(String username) {
        bumpTokenVersionAndRevokeSessions(username);
    }

    /**
     * 合并查询 token_version / role / 封禁状态（单次窄列 SELECT，不加载 avatar_url）。
     * 当 jdbc 可用时若查询异常则返回 null（fail-closed）；单测无 jdbc 时回退 users 仓储。
     */
    public AuthSnapshot loadAuthSnapshot(String username, String fallbackRole) {
        if (username == null || username.isBlank()) return null;
        String key = username.trim();
        if (jdbc != null) {
            try {
                return jdbc.query(
                        "SELECT COALESCE(token_version, 0) AS tv, COALESCE(role, 'USER') AS role, " +
                                "COALESCE(status, 'ACTIVE') AS status, banned_until " +
                                "FROM app_user WHERE username = ?",
                        rs -> {
                            if (!rs.next()) return null;
                            int tv = rs.getInt("tv");
                            String roleRaw = rs.getString("role");
                            String role = (roleRaw == null || roleRaw.isBlank())
                                    ? "USER" : roleRaw.trim().toUpperCase(Locale.ROOT);
                            boolean banned = false;
                            if ("BANNED".equalsIgnoreCase(rs.getString("status"))) {
                                java.sql.Timestamp untilTs = rs.getTimestamp("banned_until");
                                banned = (untilTs == null || untilTs.toInstant().isAfter(java.time.Instant.now()));
                            }
                            return new AuthSnapshot(tv, role, banned);
                        },
                        key
                );
            } catch (Exception e) {
                return null;
            }
        }
        String role = resolveEffectiveRole(key, fallbackRole);
        if (role == null) return null;
        return new AuthSnapshot(0, role, false);
    }

    /** 登录：验证密码并返回是否已配置密保与角色。 */
    public AuthResponse login(AuthRequest req) {
        String account = req.username().trim();
        accountAttemptLimiter.recordAttempt("login", account, 10);
        AppUser user = users.findByUsername(account).orElse(null);
        if (user == null || !encoder.matches(req.password(), user.passwordHash())) {
            throw new IllegalArgumentException("用户名或密码错误");
        }
        if (jdbc != null) {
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
        }
        int tv = getTokenVersion(user.username());
        String role = user.role() == null || user.role().isBlank() ? "USER" : user.role();
        String token = jwt.generate(user.username(), role, tv);
        accountAttemptLimiter.clear("login", account);
        registerSession(user.username(), token);
        return new AuthResponse(token, user.username(), user.hasSecurityQuestion(), role);
    }

    private static final int MAX_ACTIVE_SESSION_USERS = 10_000;
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.Deque<String>> activeSessions = new java.util.concurrent.ConcurrentHashMap<>();

    public void registerSession(String username, String token) {
        if (username == null || token == null) return;
        if (!activeSessions.containsKey(username) && activeSessions.size() >= MAX_ACTIVE_SESSION_USERS) {
            var it = activeSessions.keySet().iterator();
            int removed = 0;
            while (it.hasNext() && removed < 1000) {
                it.next();
                it.remove();
                removed++;
            }
        }
        java.util.Deque<String> deque = activeSessions.computeIfAbsent(username, k -> new java.util.ArrayDeque<>());
        synchronized (deque) {
            while (deque.size() >= 2) {
                deque.removeFirst();
            }
            deque.addLast(token);
        }
    }

    public int getTokenVersion(String username) {
        if (username == null || username.isBlank() || jdbc == null) return 0;
        try {
            Integer tv = jdbc.query(
                    "SELECT COALESCE(token_version, 0) FROM app_user WHERE username = ?",
                    rs -> rs.next() ? rs.getInt(1) : 0,
                    username.trim());
            return tv == null ? 0 : tv;
        } catch (Exception e) {
            return 0;
        }
    }

    public boolean isTokenVersionValid(String username, int tokenVersion) {
        if (username == null || username.isBlank() || jdbc == null) return true;
        Integer current = jdbc.query(
                "SELECT COALESCE(token_version, 0) FROM app_user WHERE username = ?",
                rs -> rs.next() ? rs.getInt(1) : null,
                username.trim());
        return current != null && current == tokenVersion;
    }

    public void bumpTokenVersionAndRevokeSessions(String username) {
        if (username == null || username.isBlank()) return;
        String key = username.trim();
        // 置为空队列而非 remove，确保未重新登录前内存会话校验也立即拒绝旧 token
        activeSessions.put(key, new java.util.ArrayDeque<>());
        if (jdbc != null) {
            jdbc.update("UPDATE app_user SET token_version = COALESCE(token_version, 0) + 1 WHERE username = ?", key);
        }
    }

    /** 查库获取当前有效角色（若用户已删除返回 null；无仓储 stub 回退 JWT 中角色）。 */
    public String resolveEffectiveRole(String username, String fallbackRole) {
        if (username == null || username.isBlank()) return null;
        if (users == null) return fallbackRole;
        try {
            return users.findByUsername(username.trim())
                    .map(u -> (u.role() == null || u.role().isBlank()) ? "USER" : u.role().trim().toUpperCase(Locale.ROOT))
                    .orElse(null);
        } catch (Exception e) {
            return fallbackRole;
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
        accountAttemptLimiter.recordAttempt("question", username, 10);
        AppUser user = users.findByUsername(username.trim())
                .orElseThrow(() -> new IllegalArgumentException(SECURITY_RECOVERY_UNAVAILABLE));
        if (!user.hasSecurityQuestion()) {
            throw new IllegalArgumentException(SECURITY_RECOVERY_UNAVAILABLE);
        }
        return user.securityQuestion();
    }

    /** 忘记密码第二步：校验新密码一致 + 图形验证码 + 密保答案后重置密码。 */
    public void resetPassword(ResetPasswordRequest req) {
        if (!req.newPassword().equals(req.confirmPassword())) {
            throw new IllegalArgumentException("两次输入的新密码不一致");
        }
        String account = req.username().trim();
        accountAttemptLimiter.recordAttempt("recovery", account, 5);
        captchaService.verifyOrThrow(req.captchaId(), req.captchaCode());
        AppUser user = users.findByUsername(account).orElse(null);
        if (user == null || !user.hasSecurityQuestion()
                || !encoder.matches(normalizeAnswer(req.securityAnswer()), user.securityAnswerHash())) {
            throw new IllegalArgumentException(SECURITY_RECOVERY_UNAVAILABLE);
        }
        users.updatePassword(user.username(), encoder.encode(req.newPassword()));
        bumpTokenVersionAndRevokeSessions(user.username());
        accountAttemptLimiter.clear("recovery", account);
    }

    /** 已登录用户修改密码：校验旧密码 -> 更新新密码 -> 吊销旧会话 -> 签发新 JWT。 */
    public AuthResponse changePassword(String username, String oldPassword, String newPassword, String confirmPassword) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("请先登录");
        }
        String key = username.trim();
        if (oldPassword == null || oldPassword.isBlank()) {
            throw new IllegalArgumentException("请输入当前密码");
        }
        if (newPassword == null || newPassword.length() < 6) {
            throw new IllegalArgumentException("新密码长度至少为 6 位");
        }
        if (!newPassword.equals(confirmPassword)) {
            throw new IllegalArgumentException("两次输入的新密码不一致");
        }
        if (oldPassword.equals(newPassword)) {
            throw new IllegalArgumentException("新密码不能与当前密码相同");
        }
        AppUser user = users.findByUsername(key)
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        if (!encoder.matches(oldPassword, user.passwordHash())) {
            throw new IllegalArgumentException("当前密码不正确");
        }
        users.updatePassword(user.username(), encoder.encode(newPassword));
        bumpTokenVersionAndRevokeSessions(user.username());
        int nextTv = getTokenVersion(user.username());
        String role = user.role() == null || user.role().isBlank() ? "USER" : user.role();
        String token = jwt.generate(user.username(), role, nextTv);
        registerSession(user.username(), token);
        return new AuthResponse(token, user.username(), user.hasSecurityQuestion(), role);
    }

    /** 用户自助注销账号（校验密码，拒绝管理员自助注销）。 */
    public void deleteAccount(String username, String currentPassword) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("请先登录");
        }
        if (currentPassword == null || currentPassword.isBlank()) {
            throw new IllegalArgumentException("请输入当前密码以确认注销");
        }
        String key = username.trim();
        AppUser user = users.findByUsername(key)
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        if ("ADMIN".equalsIgnoreCase(user.role())) {
            throw new IllegalArgumentException("管理员账号不支持自助注销");
        }
        if (!encoder.matches(currentPassword, user.passwordHash())) {
            throw new IllegalArgumentException("密码不正确，无法注销账号");
        }
        bumpTokenVersionAndRevokeSessions(user.username());
        securityConfiguredUsers.remove(user.username());
        if (jdbc != null) {
            jdbc.update("DELETE FROM app_user WHERE id = ?", user.id());
        }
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
