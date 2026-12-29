package com.travel.planner.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.PostCommentVO;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 旅行帖子与规划分享仓库（travel_post + travel_post_like）。 */
@Repository
public class TravelPostRepository {

    public record PostView(
            String id,
            long authorId,
            String authorUsername,
            String authorDisplayName,
            String authorAvatarUrl,
            String authorSignature,
            String title,
            String destination,
            String content,
            String tripId,
            TripPlan tripPlan,
            List<String> images,
            String visibility,
            int likesCount,
            boolean likedByMe,
            int commentsCount,
            int cloneCount,
            int favoritesCount,
            boolean favoritedByMe,
            boolean isMine,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        public PostView(String id, long authorId, String authorUsername, String authorDisplayName,
                        String authorAvatarUrl, String authorSignature, String title, String destination,
                        String content, String tripId, TripPlan tripPlan, List<String> images,
                        String visibility, int likesCount, boolean likedByMe, int commentsCount,
                        int cloneCount, boolean favoritedByMe, boolean isMine,
                        OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, authorId, authorUsername, authorDisplayName, authorAvatarUrl, authorSignature,
                    title, destination, content, tripId, tripPlan, images, visibility, likesCount,
                    likedByMe, commentsCount, cloneCount, 0, favoritedByMe, isMine, createdAt, updatedAt);
        }

        public PostView(String id, long authorId, String authorUsername, String authorDisplayName,
                        String authorAvatarUrl, String authorSignature, String title, String destination,
                        String content, String tripId, TripPlan tripPlan, String visibility,
                        int likesCount, boolean likedByMe, boolean isMine,
                        OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, authorId, authorUsername, authorDisplayName, authorAvatarUrl, authorSignature,
                    title, destination, content, tripId, tripPlan, List.of(), visibility,
                    likesCount, likedByMe, 0, 0, 0, false, isMine, createdAt, updatedAt);
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    private static final String DETAIL_SELECT = """
            SELECT p.id, p.author_id, u.username AS author_username, u.nickname AS author_nickname,
                   u.avatar_url AS author_avatar, u.signature AS author_signature,
                   p.title, p.destination, p.content, p.trip_id, p.trip_snapshot::text AS trip_json,
                   p.images::text AS images_json, p.visibility, p.likes_count,
                   EXISTS(SELECT 1 FROM travel_post_like l WHERE l.post_id = p.id AND l.user_id = ?) AS liked_by_me,
                   (SELECT count(*) FROM travel_post_comment c WHERE c.post_id = p.id) AS comments_count,
                   p.clone_count,
                   (SELECT count(*) FROM travel_post_favorite f2 WHERE f2.post_id = p.id) AS favorites_count,
                   EXISTS(SELECT 1 FROM travel_post_favorite f WHERE f.post_id = p.id AND f.user_id = ?) AS favorited_by_me,
                   p.created_at, p.updated_at
            FROM travel_post p
            JOIN app_user u ON p.author_id = u.id
            """;

    /** 列表轻量查询：大体积 Base64 头像改由头像端点按需加载，避免 60 条列表夹带几十 MB 数据。 */
    private static final String LIST_SELECT = """
            SELECT p.id, p.author_id, u.username AS author_username, u.nickname AS author_nickname,
                   CASE WHEN u.avatar_url IS NOT NULL AND u.avatar_url LIKE 'data:image/%' AND length(u.avatar_url) > 1024
                        THEN '/api/profile/user/' || u.username || '/avatar'
                        ELSE u.avatar_url END AS author_avatar,
                   u.signature AS author_signature,
                   p.title, p.destination, p.content, p.trip_id, p.trip_snapshot::text AS trip_json,
                   p.images::text AS images_json, p.visibility, p.likes_count,
                   EXISTS(SELECT 1 FROM travel_post_like l WHERE l.post_id = p.id AND l.user_id = ?) AS liked_by_me,
                   (SELECT count(*) FROM travel_post_comment c WHERE c.post_id = p.id) AS comments_count,
                   p.clone_count,
                   (SELECT count(*) FROM travel_post_favorite f2 WHERE f2.post_id = p.id) AS favorites_count,
                   EXISTS(SELECT 1 FROM travel_post_favorite f WHERE f.post_id = p.id AND f.user_id = ?) AS favorited_by_me,
                   p.created_at, p.updated_at
            FROM travel_post p
            JOIN app_user u ON p.author_id = u.id
            """;

    public TravelPostRepository(JdbcTemplate jdbc) {
        this(jdbc, new ObjectMapper());
    }

    @Autowired
    public TravelPostRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
    }

    private RowMapper<PostView> rowMapper(Long viewerId) {
        long vid = viewerId == null ? -1L : viewerId;
        return (rs, rowNum) -> {
            long authorId = rs.getLong("author_id");
            String username = rs.getString("author_username");
            String nickname = rs.getString("author_nickname");
            String displayName = (nickname != null && !nickname.isBlank()) ? nickname.trim() : username;
            return new PostView(
                    rs.getString("id"),
                    authorId,
                    username,
                    displayName,
                    nullToEmpty(rs.getString("author_avatar")),
                    nullToEmpty(rs.getString("author_signature")),
                    rs.getString("title"),
                    nullToEmpty(rs.getString("destination")),
                    rs.getString("content"),
                    rs.getString("trip_id"),
                    fromJson(rs.getString("trip_json")),
                    parseImages(rs.getString("images_json")),
                    rs.getString("visibility"),
                    rs.getInt("likes_count"),
                    rs.getBoolean("liked_by_me"),
                    rs.getInt("comments_count"),
                    rs.getInt("clone_count"),
                    rs.getInt("favorites_count"),
                    rs.getBoolean("favorited_by_me"),
                    authorId == vid,
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class)
            );
        };
    }

    /** 社区公开帖子列表（默认第一页 20 条，兼容旧无分页调用）。 */
    public List<PostView> listPublic(Long viewerId, String query, String dest) {
        return listPublic(viewerId, query, dest, 1, 60);
    }

    /** 社区公开帖子分页列表（支持关键词与目的地筛选）。 */
    public List<PostView> listPublic(Long viewerId, String query, String dest, int page, int size) {
        long vid = viewerId == null ? -1L : viewerId;
        String q = normalizeLike(query);
        String d = normalizeLike(dest);
        int offset = (Math.max(1, page) - 1) * Math.max(1, size);
        String sql = LIST_SELECT + """
                WHERE p.visibility = 'PUBLIC'
                  AND (? = '' OR p.title ILIKE '%' || ? || '%' ESCAPE '\\'
                       OR p.destination ILIKE '%' || ? || '%' ESCAPE '\\'
                       OR p.content ILIKE '%' || ? || '%' ESCAPE '\\')
                  AND (? = '' OR p.destination ILIKE '%' || ? || '%' ESCAPE '\\')
                ORDER BY p.created_at DESC
                LIMIT ? OFFSET ?
                """;
        return jdbc.query(sql, rowMapper(viewerId), vid, vid, q, q, q, q, d, d, size, offset);
    }

    public long countPublic(String query, String dest) {
        String q = normalizeLike(query);
        String d = normalizeLike(dest);
        Long n = jdbc.queryForObject("""
                SELECT count(*) FROM travel_post p
                WHERE p.visibility = 'PUBLIC'
                  AND (? = '' OR p.title ILIKE '%' || ? || '%' ESCAPE '\\'
                       OR p.destination ILIKE '%' || ? || '%' ESCAPE '\\'
                       OR p.content ILIKE '%' || ? || '%' ESCAPE '\\')
                  AND (? = '' OR p.destination ILIKE '%' || ? || '%' ESCAPE '\\')
                """, Long.class, q, q, q, q, d, d);
        return n == null ? 0L : n;
    }

    /** 查询某位作者的帖子（includePrivate=true 仅用于作者本人，增加上限保护）。 */
    public List<PostView> listByAuthor(long authorId, Long viewerId, boolean includePrivate) {
        return listByAuthor(authorId, viewerId, includePrivate, "all", 1, 100);
    }

    /** SQL 级筛选与分页查询作者帖子（filter 支持 all / with_trip / private）。 */
    public List<PostView> listByAuthor(long authorId, Long viewerId, boolean includePrivate,
                                       String filter, int page, int size) {
        long vid = viewerId == null ? -1L : viewerId;
        int offset = (Math.max(1, page) - 1) * Math.max(1, size);
        String extra = authorFilterClause(includePrivate, filter);
        String sql = LIST_SELECT + " WHERE p.author_id = ?" + extra + " ORDER BY p.created_at DESC LIMIT ? OFFSET ?";
        return jdbc.query(sql, rowMapper(viewerId), vid, vid, authorId, size, offset);
    }

    public long countByAuthor(long authorId, boolean includePrivate, String filter) {
        String extra = authorFilterClause(includePrivate, filter);
        Long n = jdbc.queryForObject("SELECT count(*) FROM travel_post p WHERE p.author_id = ?" + extra,
                Long.class, authorId);
        return n == null ? 0L : n;
    }

    public int countByAuthor(long authorId, boolean includePrivate) {
        return (int) countByAuthor(authorId, includePrivate, "all");
    }

    private static String authorFilterClause(boolean includePrivate, String filter) {
        StringBuilder sb = new StringBuilder();
        if (!includePrivate) {
            sb.append(" AND p.visibility = 'PUBLIC' ");
        } else if ("private".equalsIgnoreCase(filter)) {
            sb.append(" AND p.visibility = 'PRIVATE' ");
        }
        if ("with_trip".equalsIgnoreCase(filter)) {
            sb.append(" AND p.trip_snapshot IS NOT NULL ");
        }
        return sb.toString();
    }

    public Optional<PostView> findById(String id, Long viewerId) {
        long vid = viewerId == null ? -1L : viewerId;
        return jdbc.query(DETAIL_SELECT + " WHERE p.id = ?", rowMapper(viewerId), vid, vid, id)
                .stream().findFirst();
    }

    public String insert(long authorId, String title, String destination, String content,
                         String tripId, TripPlan tripSnapshot, String visibility) {
        return insert(authorId, title, destination, content, tripId, tripSnapshot, List.of(), visibility);
    }

    public String insert(long authorId, String title, String destination, String content,
                         String tripId, TripPlan tripSnapshot, List<String> images, String visibility) {
        String id = "post-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String snapJson = toJsonOrEmpty(tripSnapshot);
        String imagesJson = toImagesJson(images);
        jdbc.update("""
                INSERT INTO travel_post(id, author_id, title, destination, content, trip_id, trip_snapshot, images, visibility)
                VALUES (?, ?, ?, ?, ?, ?, NULLIF(?, '')::jsonb, COALESCE(NULLIF(?, '')::jsonb, '[]'::jsonb), ?)
                """,
                id, authorId, title, nullToEmpty(destination), content,
                (tripId == null || tripId.isBlank()) ? null : tripId.trim(),
                snapJson, imagesJson, visibility);
        return id;
    }

    public boolean updateOwned(String id, long authorId, String title, String destination, String content,
                               String tripId, TripPlan tripSnapshot, String visibility) {
        return updateOwned(id, authorId, title, destination, content, tripId, tripSnapshot, List.of(), visibility);
    }

    public boolean updateOwned(String id, long authorId, String title, String destination, String content,
                               String tripId, TripPlan tripSnapshot, List<String> images, String visibility) {
        String snapJson = toJsonOrEmpty(tripSnapshot);
        String imagesJson = toImagesJson(images);
        return jdbc.update("""
                UPDATE travel_post
                SET title = ?, destination = ?, content = ?, trip_id = ?,
                    trip_snapshot = NULLIF(?, '')::jsonb,
                    images = COALESCE(NULLIF(?, '')::jsonb, '[]'::jsonb),
                    visibility = ?, updated_at = now()
                WHERE id = ? AND author_id = ?
                """,
                title, nullToEmpty(destination), content,
                (tripId == null || tripId.isBlank()) ? null : tripId.trim(),
                snapJson, imagesJson, visibility, id, authorId) > 0;
    }

    public boolean deleteOwned(String id, long authorId) {
        return jdbc.update("DELETE FROM travel_post WHERE id = ? AND author_id = ?", id, authorId) > 0;
    }

    @Transactional
    public LikeResult toggleLike(String postId, long userId) {
        // 先锁定帖子行，确认存在并串行化点赞计数更新，避免并发竞态或外键异常导致 500
        List<String> locked = jdbc.query("SELECT id FROM travel_post WHERE id = ? FOR UPDATE",
                (rs, n) -> rs.getString(1), postId);
        if (locked.isEmpty()) {
            throw new ResourceNotFoundException("帖子不存在或已删除");
        }
        int deleted = jdbc.update("DELETE FROM travel_post_like WHERE post_id = ? AND user_id = ?", postId, userId);
        boolean nowLiked;
        if (deleted > 0) {
            nowLiked = false;
        } else {
            jdbc.update("INSERT INTO travel_post_like(post_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    postId, userId);
            nowLiked = true;
        }
        jdbc.update("UPDATE travel_post SET likes_count = (SELECT count(*) FROM travel_post_like WHERE post_id = ?) WHERE id = ?",
                postId, postId);
        Integer count = jdbc.queryForObject("SELECT likes_count FROM travel_post WHERE id = ?", Integer.class, postId);
        return new LikeResult(nowLiked, count == null ? 0 : count);
    }

    public record LikeResult(boolean liked, int likesCount) {
    }

    public record FavoriteResult(boolean favorited, int favoritesCount) {
    }

    @Transactional
    public FavoriteResult toggleFavorite(String postId, long userId) {
        List<String> locked = jdbc.query("SELECT id FROM travel_post WHERE id = ? FOR UPDATE",
                (rs, n) -> rs.getString(1), postId);
        if (locked.isEmpty()) {
            throw new ResourceNotFoundException("帖子不存在或已删除");
        }
        int deleted = jdbc.update("DELETE FROM travel_post_favorite WHERE post_id = ? AND user_id = ?", postId, userId);
        boolean nowFaved;
        if (deleted > 0) {
            nowFaved = false;
        } else {
            jdbc.update("INSERT INTO travel_post_favorite(post_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    postId, userId);
            nowFaved = true;
        }
        Integer count = jdbc.queryForObject("SELECT count(*) FROM travel_post_favorite WHERE post_id = ?", Integer.class, postId);
        return new FavoriteResult(nowFaved, count == null ? 0 : count);
    }

    public void incrementCloneCount(String postId) {
        jdbc.update("UPDATE travel_post SET clone_count = clone_count + 1 WHERE id = ?", postId);
    }

    public List<PostCommentVO> listComments(String postId, Long viewerId) {
        long vid = viewerId == null ? -1L : viewerId;
        return jdbc.query("""
                SELECT c.id, c.post_id, c.author_id, u.username AS author_username, u.nickname AS author_nickname,
                       CASE WHEN u.avatar_url IS NOT NULL AND u.avatar_url LIKE 'data:image/%' AND length(u.avatar_url) > 1024
                            THEN '/api/profile/user/' || u.username || '/avatar'
                            ELSE u.avatar_url END AS author_avatar,
                       c.content, c.likes_count,
                       EXISTS(SELECT 1 FROM travel_post_comment_like l WHERE l.comment_id = c.id AND l.user_id = ?) AS liked_by_me,
                       c.created_at
                FROM travel_post_comment c
                JOIN app_user u ON c.author_id = u.id
                WHERE c.post_id = ?
                ORDER BY c.created_at DESC
                LIMIT 100
                """,
                (rs, n) -> {
                    long authorId = rs.getLong("author_id");
                    String uname = rs.getString("author_username");
                    String nick = rs.getString("author_nickname");
                    String display = (nick != null && !nick.isBlank()) ? nick.trim() : uname;
                    return new PostCommentVO(
                            rs.getString("id"),
                            rs.getString("post_id"),
                            uname,
                            display,
                            nullToEmpty(rs.getString("author_avatar")),
                            rs.getString("content"),
                            rs.getInt("likes_count"),
                            rs.getBoolean("liked_by_me"),
                            authorId == vid,
                            rs.getObject("created_at", OffsetDateTime.class));
                },
                vid, postId);
    }

    public PostCommentVO insertComment(String postId, long authorId, String content) {
        String id = "cmt-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update("INSERT INTO travel_post_comment(id, post_id, author_id, content) VALUES (?, ?, ?, ?)",
                id, postId, authorId, content.trim());
        return jdbc.queryForObject("""
                SELECT c.id, c.post_id, c.author_id, c.content, c.created_at,
                       u.username AS author_username,
                       COALESCE(u.nickname, '') AS author_nickname,
                       COALESCE(u.avatar_url, '') AS author_avatar
                FROM travel_post_comment c
                JOIN app_user u ON u.id = c.author_id
                WHERE c.id = ?
                """,
                (rs, n) -> {
                    String uname = rs.getString("author_username");
                    String nick = rs.getString("author_nickname");
                    String display = (nick != null && !nick.isBlank()) ? nick.trim() : uname;
                    return new PostCommentVO(
                            rs.getString("id"),
                            rs.getString("post_id"),
                            uname,
                            display,
                            nullToEmpty(rs.getString("author_avatar")),
                            rs.getString("content"),
                            0,
                            false,
                            true,
                            rs.getObject("created_at", OffsetDateTime.class));
                },
                id);
    }

    public record CommentPostAccess(String visibility, long authorId) {
    }

    /** 查询评论所属帖子的可见性与作者 ID（用于评论点赞越权校验）。 */
    public Optional<CommentPostAccess> findPostAccessByCommentId(String commentId) {
        return jdbc.query("""
                SELECT p.visibility, p.author_id
                FROM travel_post_comment c
                JOIN travel_post p ON p.id = c.post_id
                WHERE c.id = ?
                """,
                (rs, n) -> new CommentPostAccess(rs.getString("visibility"), rs.getLong("author_id")),
                commentId).stream().findFirst();
    }

    public boolean deleteCommentOwned(String commentId, long authorId) {
        return jdbc.update("DELETE FROM travel_post_comment WHERE id = ? AND author_id = ?", commentId, authorId) > 0;
    }

    @Transactional
    public LikeResult toggleCommentLike(String commentId, long userId) {
        List<String> locked = jdbc.query("SELECT id FROM travel_post_comment WHERE id = ? FOR UPDATE",
                (rs, n) -> rs.getString(1), commentId);
        if (locked.isEmpty()) {
            throw new ResourceNotFoundException("评论不存在或已删除");
        }
        int deleted = jdbc.update("DELETE FROM travel_post_comment_like WHERE comment_id = ? AND user_id = ?",
                commentId, userId);
        boolean nowLiked;
        if (deleted > 0) {
            nowLiked = false;
        } else {
            jdbc.update("INSERT INTO travel_post_comment_like(comment_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    commentId, userId);
            nowLiked = true;
        }
        jdbc.update("UPDATE travel_post_comment SET likes_count = (SELECT count(*) FROM travel_post_comment_like WHERE comment_id = ?) WHERE id = ?",
                commentId, commentId);
        Integer count = jdbc.queryForObject("SELECT likes_count FROM travel_post_comment WHERE id = ?", Integer.class, commentId);
        return new LikeResult(nowLiked, count == null ? 0 : count);
    }

    private String toJsonOrEmpty(TripPlan plan) {
        if (plan == null) {
            return "";
        }
        try {
            return mapper.writeValueAsString(plan);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化行程快照失败", e);
        }
    }

    private TripPlan fromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(json, TripPlan.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private List<String> parseImages(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = mapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
            if (list == null) {
                return List.of();
            }
            return list.stream().filter(s -> s != null && !s.isBlank()).toList();
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private String toImagesJson(List<String> images) {
        if (images == null || images.isEmpty()) {
            return "[]";
        }
        List<String> cleaned = images.stream()
                .filter(s -> s != null && !s.isBlank())
                .limit(9)
                .toList();
        try {
            return mapper.writeValueAsString(cleaned);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 转义 ILIKE 特殊字符（先转义反斜杠本身，再转义 % 与 _）。 */
    public static String normalizeLike(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
