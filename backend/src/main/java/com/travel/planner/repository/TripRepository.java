package com.travel.planner.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripSummaryVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 行程落库：trip 表存整包 TripPlan JSON + 目的地/天数/标题冗余列。
 * 统一注入 Spring ObjectMapper；入库前对文本字段安全截断，重命名同步更新 plan_json。
 */
@Repository
public class TripRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record TripRow(String id, String destination, int days, String title, String planJson,
                          OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    public record TripMeta(String id, String title, String destination, int days, String shareToken,
                           TripPlan plan, OffsetDateTime createdAt, OffsetDateTime updatedAt, Long ownerId) {
        /** 兼容旧 8 参构造器（未知 ownerId 时为 null）。 */
        public TripMeta(String id, String title, String destination, int days, String shareToken,
                        TripPlan plan, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, title, destination, days, shareToken, plan, createdAt, updatedAt, null);
        }
    }

    public TripRepository(JdbcTemplate jdbc) {
        this(jdbc, new ObjectMapper());
    }

    @Autowired
    public TripRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
    }

    public void save(String id, long ownerId, TripPlan plan) {
        String json = toJson(plan);
        jdbc.update("INSERT INTO trip(id, owner_id, destination, days, title, plan_json) VALUES (?, ?, ?, ?, ?, ?::jsonb) " +
                        "ON CONFLICT (id) DO UPDATE SET destination=EXCLUDED.destination, days=EXCLUDED.days, " +
                        "title=EXCLUDED.title, plan_json=EXCLUDED.plan_json, updated_at=now()",
                id, ownerId, truncate(plan.destination(), 128), plan.days() == null ? 0 : plan.days(),
                truncateNullable(plan.title(), 255), json);
    }

    /** 按 ID + owner 或协作成员取行程（属主/成员校验内嵌在 SQL）。 */
    public Optional<TripPlan> findOwned(String id, long ownerId) {
        return jdbc.query(
                "SELECT plan_json FROM trip WHERE id = ? AND (owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = trip.id AND m.user_id = ?))",
                (rs, n) -> fromJson(rs.getString(1)), id, ownerId, ownerId).stream().findFirst();
    }

    /** 按 ID + owner 或协作成员取完整行程元数据（含分享令牌与时间戳）。 */
    public Optional<TripMeta> findMetaOwned(String id, long ownerId) {
        return jdbc.query(
                "SELECT id, title, destination, days, share_token, plan_json, created_at, updated_at, owner_id " +
                        "FROM trip WHERE id = ? AND (owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = trip.id AND m.user_id = ?))",
                (rs, n) -> new TripMeta(
                        rs.getString("id"),
                        rs.getString("title"),
                        rs.getString("destination"),
                        rs.getInt("days"),
                        rs.getString("share_token"),
                        fromJson(rs.getString("plan_json")),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class),
                        rs.getLong("owner_id")),
                id, ownerId, ownerId).stream().findFirst();
    }

    /** 在事务内对属主或协作成员行程加行级排他锁（FOR UPDATE），串行化版本号递增与并发写入。 */
    public Optional<TripPlan> lockOwnedForUpdate(String id, long ownerId) {
        return jdbc.query(
                "SELECT plan_json FROM trip WHERE id = ? AND (owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = trip.id AND m.user_id = ?)) FOR UPDATE",
                (rs, n) -> fromJson(rs.getString(1)), id, ownerId, ownerId).stream().findFirst();
    }

    /** 只判断是否存在某行程（用于属主校验失败时区分 404/403）。 */
    public boolean existsById(String id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM trip WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    /** 统计用户行程总数（含受邀协作行程）。 */
    public long countByOwner(long ownerId) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM trip WHERE owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = trip.id AND m.user_id = ?)",
                Long.class, ownerId, ownerId);
        return n == null ? 0L : n;
    }

    /** 分页轻量摘要列表（含受邀协作行程，不读取整包 plan_json）。 */
    public List<TripSummaryVO> listSummariesByOwner(long ownerId, int page, int size) {
        int offset = (Math.max(1, page) - 1) * Math.max(1, size);
        return jdbc.query(
                "SELECT id, title, destination, days, " +
                        "plan_json->>'startDate' AS start_date, " +
                        "plan_json->>'travelers' AS travelers, " +
                        "CASE WHEN (plan_json->>'budgetEstimate') ~ '^-?[0-9]+(\\.[0-9]+)?$' " +
                        "     THEN (plan_json->>'budgetEstimate')::double precision ELSE NULL END AS budget_estimate, " +
                        "created_at, updated_at " +
                        "FROM trip WHERE owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = trip.id AND m.user_id = ?) " +
                        "ORDER BY updated_at DESC LIMIT ? OFFSET ?",
                (rs, n) -> {
                    Number budget = (Number) rs.getObject("budget_estimate");
                    return new TripSummaryVO(
                            rs.getString("id"),
                            rs.getString("title"),
                            rs.getString("destination"),
                            rs.getInt("days"),
                            rs.getString("start_date"),
                            budget == null ? null : budget.doubleValue(),
                            rs.getString("travelers"),
                            rs.getObject("created_at", OffsetDateTime.class),
                            rs.getObject("updated_at", OffsetDateTime.class));
                },
                ownerId, ownerId, size, offset);
    }

    /** 兼容旧列表接口（增加 200 条上限保护）。 */
    public List<TripRow> listByOwner(long ownerId) {
        return jdbc.query("SELECT id, destination, days, title, plan_json, created_at, updated_at " +
                        "FROM trip WHERE owner_id = ? ORDER BY updated_at DESC LIMIT 200",
                (rs, n) -> new TripRow(rs.getString("id"), rs.getString("destination"), rs.getInt("days"),
                        rs.getString("title"), rs.getString("plan_json"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class)), ownerId);
    }

    public boolean deleteOwned(String id, long ownerId) {
        return jdbc.update("DELETE FROM trip WHERE id = ? AND owner_id = ?", id, ownerId) > 0;
    }

    /** 重命名我的行程：同步更新冗余列 title 与 plan_json.title，保证读写一致。 */
    public boolean renameOwned(String id, long ownerId, String title) {
        String safeTitle = truncate(title, 255);
        return jdbc.update(
                "UPDATE trip SET title = ?, " +
                        "plan_json = jsonb_set(plan_json, '{title}', to_jsonb(?::text), true), " +
                        "updated_at = now() " +
                        "WHERE id = ? AND owner_id = ?",
                safeTitle, safeTitle, id, ownerId) > 0;
    }

    /** 生成/刷新分享令牌（属主校验内嵌 SQL），返回新 token；越权返回 empty。 */
    public Optional<String> issueShareToken(String id, long ownerId) {
        String token = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        int n = jdbc.update("UPDATE trip SET share_token = ? WHERE id = ? AND owner_id = ?", token, id, ownerId);
        return n > 0 ? Optional.of(token) : Optional.empty();
    }

    /** 撤销分享令牌。 */
    public boolean revokeShareToken(String id, long ownerId) {
        return jdbc.update("UPDATE trip SET share_token = NULL WHERE id = ? AND owner_id = ?", id, ownerId) > 0;
    }

    /** 按分享令牌取行程（免登录只读，仅返回 plan_json）。 */
    public Optional<TripPlan> findByShareToken(String token) {
        return jdbc.query("SELECT plan_json FROM trip WHERE share_token = ?",
                (rs, n) -> fromJson(rs.getString(1)), token).stream().findFirst();
    }

    // ===== 阶段三：版本记录 =====

    /** 当前最大版本号（无记录返回 0）。 */
    public int maxVersion(String tripId) {
        Integer v = jdbc.queryForObject("SELECT COALESCE(MAX(version), 0) FROM trip_revision WHERE trip_id = ?",
                Integer.class, tripId);
        return v == null ? 0 : v;
    }

    /** 保存一个修订版本（禁止 ON CONFLICT 静默覆盖；版本号并发安全由调用方行锁保障）。 */
    public void saveRevision(String tripId, int version, TripPlan plan, String note) {
        String safeNote = truncateNullable(note, 255);
        jdbc.update("INSERT INTO trip_revision(trip_id, version, plan_json, note) VALUES (?, ?, ?::jsonb, ?)",
                tripId, version, toJson(plan), safeNote);
    }

    /** 读取指定版本。 */
    public Optional<TripPlan> revision(String tripId, int version) {
        return jdbc.query("SELECT plan_json FROM trip_revision WHERE trip_id = ? AND version = ?",
                (rs, n) -> fromJson(rs.getString(1)), tripId, version).stream().findFirst();
    }

    /** 版本列表摘要。 */
    public List<Map<String, Object>> revisions(String tripId) {
        return jdbc.query("SELECT version, note, created_at FROM trip_revision WHERE trip_id = ? ORDER BY version DESC",
                (rs, n) -> Map.<String, Object>of(
                        "version", rs.getInt("version"),
                        "note", rs.getString("note") == null ? "" : rs.getString("note"),
                        "createdAt", rs.getObject("created_at", OffsetDateTime.class).toString()),
                tripId);
    }

    /** 应用版本/更新行程：把 plan_json 与冗余列同步写回 trip（属主校验由调用方保证）。 */
    public boolean applyRevision(String tripId, TripPlan plan) {
        return jdbc.update("UPDATE trip SET plan_json=?::jsonb, title=?, destination=?, days=?, updated_at=now() WHERE id=?",
                toJson(plan), truncateNullable(plan.title(), 255), truncate(plan.destination(), 128),
                plan.days() == null ? 0 : plan.days(), tripId) > 0;
    }

    private String toJson(TripPlan plan) {
        try {
            return mapper.writeValueAsString(plan);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("行程序列化失败", e);
        }
    }

    private TripPlan fromJson(String json) {
        try {
            return mapper.readValue(json, TripPlan.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("行程反序列化失败", e);
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    private static String truncateNullable(String s, int maxLen) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
