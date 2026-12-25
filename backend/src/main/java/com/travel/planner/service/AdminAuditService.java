package com.travel.planner.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 管理员关键操作审计日志服务（容错写库，不因审计表异常阻塞主业务）。 */
@Service
public class AdminAuditService {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditService.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    @Autowired
    public AdminAuditService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    public AdminAuditService(JdbcTemplate jdbc) {
        this(jdbc, new ObjectMapper());
    }

    public void record(String adminUsername, String action, String targetType, String targetId,
                       String reason, Map<String, Object> detail) {
        if (jdbc == null) {
            return;
        }
        try {
            String detailJson = (detail == null || detail.isEmpty()) ? null : objectMapper.writeValueAsString(detail);
            jdbc.update(
                    "INSERT INTO admin_audit_log (admin_username, action, target_type, target_id, reason, detail_json) " +
                            "VALUES (?, ?, ?, ?, ?, ?)",
                    truncate(adminUsername, 64),
                    truncate(action, 64),
                    truncate(targetType, 32),
                    truncate(targetId, 128),
                    truncateNullable(reason, 500),
                    detailJson
            );
        } catch (Exception e) {
            log.warn("写入管理员审计日志失败 action={} target={}/{}: {}", action, targetType, targetId, e.getMessage());
        }
    }

    public List<Map<String, Object>> listRecent(int limit) {
        if (jdbc == null) {
            return List.of();
        }
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        return jdbc.queryForList(
                "SELECT id, admin_username AS \"adminUsername\", action, target_type AS \"targetType\", " +
                        "target_id AS \"targetId\", reason, detail_json AS \"detailJson\", created_at AS \"createdAt\" " +
                        "FROM admin_audit_log ORDER BY created_at DESC LIMIT ?",
                safeLimit
        );
    }

    private static String truncate(String s, int maxLen) {
        String v = s == null ? "" : s.trim();
        return v.length() > maxLen ? v.substring(0, maxLen) : v;
    }

    private static String truncateNullable(String s, int maxLen) {
        if (s == null) return null;
        String v = s.trim();
        if (v.isEmpty()) return null;
        return v.length() > maxLen ? v.substring(0, maxLen) : v;
    }
}
