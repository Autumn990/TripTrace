package com.travel.planner.service;

import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.ForbiddenException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** 社区帖子与评论举报队列服务。 */
@Service
public class ContentReportService {

    private final JdbcTemplate jdbc;
    private final TravelPostRepository postRepository;
    private final UserRepository userRepository;

    public ContentReportService(JdbcTemplate jdbc,
                                TravelPostRepository postRepository,
                                UserRepository userRepository) {
        this.jdbc = jdbc;
        this.postRepository = postRepository;
        this.userRepository = userRepository;
    }

    public Map<String, Object> reportPost(String postId, String reporterUsername, String reason, String detail) {
        long uid = requireUserId(reporterUsername);
        TravelPostRepository.PostView post = postRepository.findById(postId, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(post.visibility()) && !post.isMine()) {
            throw new ForbiddenException("无权操作该私密帖子");
        }
        return createReport(uid, "POST", postId, reason, detail);
    }

    public Map<String, Object> reportComment(String commentId, String reporterUsername, String reason, String detail) {
        long uid = requireUserId(reporterUsername);
        TravelPostRepository.CommentPostAccess access = postRepository.findPostAccessByCommentId(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("评论不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(access.visibility()) && access.authorId() != uid) {
            throw new ForbiddenException("无权操作该私密帖子下的评论");
        }
        return createReport(uid, "COMMENT", commentId, reason, detail);
    }

    private Map<String, Object> createReport(long reporterId, String targetType, String targetId,
                                             String reason, String detail) {
        String safeReason = normalizeText(reason, 64);
        if (safeReason.isEmpty()) {
            throw new IllegalArgumentException("请选择举报原因");
        }
        String safeDetail = normalizeText(detail, 500);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM content_report WHERE reporter_id = ? AND target_type = ? AND target_id = ? AND status = 'PENDING'",
                Integer.class, reporterId, targetType, targetId
        );
        if (exists != null && exists > 0) {
            return Map.of("ok", true, "duplicate", true, "message", "您已举报过该内容，正在等待管理员处理");
        }
        String id = "rpt-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try {
            jdbc.update(
                    "INSERT INTO content_report (id, reporter_id, target_type, target_id, reason, detail, status) " +
                            "VALUES (?, ?, ?, ?, ?, ?, 'PENDING')",
                    id, reporterId, targetType, targetId, safeReason, safeDetail.isEmpty() ? null : safeDetail
            );
        } catch (DuplicateKeyException e) {
            return Map.of("ok", true, "duplicate", true, "message", "您已举报过该内容，正在等待管理员处理");
        }
        return Map.of("ok", true, "id", id, "duplicate", false, "message", "举报已提交，我们会尽快核实处理");
    }

    public List<Map<String, Object>> listReports(String status, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        String normStatus = (status == null || status.isBlank()) ? "ALL" : status.trim().toUpperCase(Locale.ROOT);
        String baseSql =
                "SELECT r.id, r.target_type AS \"targetType\", r.target_id AS \"targetId\", r.reason, r.detail, " +
                        "r.status, r.handled_by AS \"handledBy\", r.handle_note AS \"handleNote\", " +
                        "r.handled_at AS \"handledAt\", r.created_at AS \"createdAt\", " +
                        "u.username AS \"reporterUsername\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"reporterName\", " +
                        "CASE WHEN r.target_type = 'POST' THEN (SELECT p.title FROM travel_post p WHERE p.id = r.target_id) " +
                        "     ELSE (SELECT c.content FROM travel_post_comment c WHERE c.id = r.target_id) END AS \"targetPreview\" " +
                        "FROM content_report r JOIN app_user u ON u.id = r.reporter_id ";
        if ("ALL".equals(normStatus)) {
            return jdbc.queryForList(baseSql + "ORDER BY r.created_at DESC LIMIT ?", safeLimit);
        }
        return jdbc.queryForList(baseSql + "WHERE r.status = ? ORDER BY r.created_at DESC LIMIT ?", normStatus, safeLimit);
    }

    public Map<String, Object> handleReport(String reportId, String adminUsername, String status, String handleNote) {
        String nextStatus = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!"RESOLVED".equals(nextStatus) && !"DISMISSED".equals(nextStatus)) {
            throw new IllegalArgumentException("处理状态仅支持 RESOLVED 或 DISMISSED");
        }
        String note = normalizeText(handleNote, 500);
        int n = jdbc.update(
                "UPDATE content_report SET status = ?, handled_by = ?, handle_note = ?, handled_at = NOW() WHERE id = ?",
                nextStatus, adminUsername, note.isEmpty() ? null : note, reportId
        );
        if (n == 0) {
            throw new ResourceNotFoundException("举报记录不存在");
        }
        return Map.of("ok", true, "id", reportId, "status", nextStatus);
    }

    private long requireUserId(String username) {
        if (username == null || username.isBlank()) {
            throw new UnauthorizedException("请先登录");
        }
        AppUser user = userRepository.findByUsername(username.trim())
                .orElseThrow(() -> new UnauthorizedException("用户不存在"));
        return user.id();
    }

    private static String normalizeText(String s, int maxLen) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
