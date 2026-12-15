package com.travel.planner.repository;

import com.travel.planner.model.AppUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** 用户表访问（JdbcTemplate，避免引入 JPA 重量级依赖）。 */
@Repository
public class UserRepository {

    private final JdbcTemplate jdbc;

    private static final RowMapper<AppUser> MAPPER = (rs, n) -> new AppUser(
            rs.getLong("id"),
            rs.getString("username"),
            rs.getString("password_hash"),
            rs.getString("role"),
            rs.getString("security_question"),
            rs.getString("security_answer_hash"),
            rs.getString("nickname"),
            rs.getString("avatar_url"),
            rs.getString("signature"),
            rs.getString("bio"));

    private static final String SELECT_COLS =
            "SELECT id, username, password_hash, role, security_question, security_answer_hash, " +
                    "nickname, avatar_url, signature, bio FROM app_user";

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<AppUser> findByUsername(String username) {
        return jdbc.query(SELECT_COLS + " WHERE username = ?", MAPPER, username).stream().findFirst();
    }

    public Optional<AppUser> findById(long id) {
        return jdbc.query(SELECT_COLS + " WHERE id = ?", MAPPER, id).stream().findFirst();
    }

    public boolean existsByUsername(String username) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM app_user WHERE username = ?", Integer.class, username);
        return n != null && n > 0;
    }

    /** 轻量级查询密保是否已配置（不读取大字段 avatar_url / bio）。 */
    public boolean hasSecurityQuestion(String username) {
        List<Boolean> res = jdbc.query(
                "SELECT (security_question IS NOT NULL AND btrim(security_question) <> '' " +
                        "AND security_answer_hash IS NOT NULL AND btrim(security_answer_hash) <> '') " +
                        "FROM app_user WHERE username = ?",
                (rs, n) -> rs.getBoolean(1), username);
        return !res.isEmpty() && Boolean.TRUE.equals(res.get(0));
    }

    public void insert(String username, String passwordHash) {
        jdbc.update("INSERT INTO app_user(username, password_hash, role) VALUES (?, ?, 'USER')",
                username, passwordHash);
    }

    public void updateSecurityQuestion(String username, String question, String answerHash) {
        jdbc.update("UPDATE app_user SET security_question = ?, security_answer_hash = ?, updated_at = now() WHERE username = ?",
                question, answerHash, username);
    }

    public void updatePassword(String username, String passwordHash) {
        jdbc.update("UPDATE app_user SET password_hash = ?, updated_at = now() WHERE username = ?",
                passwordHash, username);
    }

    public void updateProfile(String username, String nickname, String avatarUrl, String signature, String bio) {
        jdbc.update("UPDATE app_user SET nickname = ?, avatar_url = ?, signature = ?, bio = ?, updated_at = now() WHERE username = ?",
                nickname, avatarUrl, signature, bio, username);
    }

    public void updateAvatar(String username, String avatarUrl) {
        jdbc.update("UPDATE app_user SET avatar_url = ?, updated_at = now() WHERE username = ?",
                avatarUrl, username);
    }
}
