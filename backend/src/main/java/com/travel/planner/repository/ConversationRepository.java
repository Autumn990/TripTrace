package com.travel.planner.repository;

import com.travel.planner.dto.ConversationSummaryVO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 会话与消息落库：conversation + chat_message。
 * 全量消息落库用于重启后历史回看及 ChatMemory 按需回灌；所有查询/删除严格按 owner_id 隔离。
 */
@Repository
public class ConversationRepository {

    private final JdbcTemplate jdbc;

    public ConversationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 会话归属：返回 owner_id，不存在返回 Optional.empty。 */
    public Optional<Long> ownerOf(String conversationId) {
        return jdbc.query("SELECT owner_id FROM conversation WHERE id = ?",
                (rs, n) -> rs.getLong(1), conversationId).stream().findFirst();
    }

    /** 首次对话时确保会话行存在，并绑定 owner。 */
    public void ensure(String conversationId, long ownerId) {
        jdbc.update("INSERT INTO conversation(id, owner_id) VALUES (?, ?) ON CONFLICT (id) DO NOTHING",
                conversationId, ownerId);
    }

    /** 追加消息并同步刷新会话 updated_at；首条用户消息同时自动填充会话标题。 */
    public void append(String conversationId, String role, String content) {
        jdbc.update("INSERT INTO chat_message(conversation_id, role, content) VALUES (?, ?, ?)",
                conversationId, role, content);
        if ("user".equals(role) && content != null && !content.isBlank()) {
            String autoTitle = content.trim().replaceAll("\\s+", " ");
            if (autoTitle.length() > 60) {
                autoTitle = autoTitle.substring(0, 60);
            }
            jdbc.update(
                    "UPDATE conversation SET updated_at = now(), " +
                            "title = COALESCE(NULLIF(title, ''), ?) WHERE id = ?",
                    autoTitle, conversationId);
        } else {
            jdbc.update("UPDATE conversation SET updated_at = now() WHERE id = ?", conversationId);
        }
    }

    /** 全量历史（含窗口外消息），按时间序。 */
    public List<Map<String, String>> history(String conversationId) {
        return jdbc.query("SELECT role, content FROM chat_message WHERE conversation_id = ? ORDER BY id",
                (rs, n) -> Map.of("role", rs.getString("role"), "content", rs.getString("content")),
                conversationId);
    }

    /** 读取最近 N 条消息（按时间正序返回），用于服务重启后回灌 ChatMemory 滑动窗口。 */
    public List<Map<String, String>> recentMessages(String conversationId, int limit) {
        List<Map<String, String>> desc = jdbc.query(
                "SELECT role, content FROM chat_message WHERE conversation_id = ? ORDER BY id DESC LIMIT ?",
                (rs, n) -> Map.of("role", rs.getString("role"), "content", rs.getString("content")),
                conversationId, Math.max(1, limit));
        Collections.reverse(desc);
        return desc;
    }

    public boolean clear(String conversationId) {
        return jdbc.update("DELETE FROM chat_message WHERE conversation_id = ?", conversationId) >= 0;
    }

    /** 仅当会话属于指定用户时清空消息（SQL 级属主纵深防御）。 */
    public boolean clearOwned(String conversationId, long ownerId) {
        return jdbc.update(
                "DELETE FROM chat_message m USING conversation c " +
                        "WHERE m.conversation_id = c.id AND c.id = ? AND c.owner_id = ?",
                conversationId, ownerId) >= 0;
    }

    /** 删除会话及其全部消息（依赖 chat_message 外键 ON DELETE CASCADE）。 */
    public boolean deleteOwned(String conversationId, long ownerId) {
        return jdbc.update("DELETE FROM conversation WHERE id = ? AND owner_id = ?", conversationId, ownerId) > 0;
    }

    public long countByOwner(long ownerId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM conversation WHERE owner_id = ?", Long.class, ownerId);
        return n == null ? 0L : n;
    }

    /** 分页会话摘要列表（含标题、最新消息预览与消息条数）。 */
    public List<ConversationSummaryVO> listSummariesByOwner(long ownerId, int page, int size) {
        int offset = (Math.max(1, page) - 1) * Math.max(1, size);
        return jdbc.query(
                "SELECT c.id, c.title, c.created_at, c.updated_at, " +
                        "(SELECT COUNT(*) FROM chat_message m WHERE m.conversation_id = c.id) AS msg_count, " +
                        "COALESCE((SELECT left(m.content, 120) FROM chat_message m " +
                        "          WHERE m.conversation_id = c.id ORDER BY m.id DESC LIMIT 1), '') AS last_msg " +
                        "FROM conversation c WHERE c.owner_id = ? ORDER BY c.updated_at DESC LIMIT ? OFFSET ?",
                (rs, n) -> new ConversationSummaryVO(
                        rs.getString("id"),
                        rs.getString("title") == null ? "" : rs.getString("title"),
                        rs.getString("last_msg"),
                        rs.getInt("msg_count"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("updated_at", OffsetDateTime.class)),
                ownerId, size, offset);
    }

    public List<String> listIdsByOwner(long ownerId) {
        return jdbc.query("SELECT id FROM conversation WHERE owner_id = ? ORDER BY updated_at DESC LIMIT 100",
                (rs, n) -> rs.getString(1), ownerId);
    }
}
