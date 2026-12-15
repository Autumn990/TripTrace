package com.travel.planner.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** 收藏地点持久化仓库（按 owner_id 隔离，支持分类/评分/标签）。 */
@Repository
public class FavoriteRepository {

    public record FavoriteRow(
            String id,
            String name,
            String location,
            String dest,
            String note,
            String category,
            Double rating,
            String tags,
            String openingHours,
            String ticketInfo,
            Double lng,
            Double lat,
            OffsetDateTime addedAt
    ) {
        public FavoriteRow(String id, String name, String location, String dest, String note,
                           String category, Double rating, String tags, OffsetDateTime addedAt) {
            this(id, name, location, dest, note, category, rating, tags, "", "", null, null, addedAt);
        }
    }

    private final JdbcTemplate jdbc;

    public FavoriteRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long countByOwner(long ownerId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM favorite_place WHERE owner_id = ?", Long.class, ownerId);
        return n == null ? 0L : n;
    }

    public List<FavoriteRow> listByOwner(long ownerId) {
        return listByOwner(ownerId, 1, 200);
    }

    public List<FavoriteRow> listByOwner(long ownerId, int page, int size) {
        int offset = (Math.max(1, page) - 1) * Math.max(1, size);
        return jdbc.query(
                "SELECT id, name, location, dest, note, category, rating, tags, opening_hours, ticket_info, lng, lat, created_at " +
                        "FROM favorite_place WHERE owner_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?",
                (rs, n) -> mapRow(rs),
                ownerId, size, offset);
    }

    public java.util.Optional<FavoriteRow> findOwned(long ownerId, String id) {
        return jdbc.query(
                "SELECT id, name, location, dest, note, category, rating, tags, opening_hours, ticket_info, lng, lat, created_at " +
                        "FROM favorite_place WHERE id = ? AND owner_id = ?",
                (rs, n) -> mapRow(rs),
                id, ownerId).stream().findFirst();
    }

    private static FavoriteRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Number ratingNum = (Number) rs.getObject("rating");
        Number lngNum = (Number) rs.getObject("lng");
        Number latNum = (Number) rs.getObject("lat");
        return new FavoriteRow(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("location"),
                rs.getString("dest"),
                rs.getString("note"),
                rs.getString("category"),
                ratingNum == null ? null : ratingNum.doubleValue(),
                rs.getString("tags"),
                rs.getString("opening_hours"),
                rs.getString("ticket_info"),
                lngNum == null ? null : lngNum.doubleValue(),
                latNum == null ? null : latNum.doubleValue(),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    public FavoriteRow insertIfAbsent(long ownerId, String name, String location, String dest,
                                      String note, String category, Double rating, String tags) {
        return insertIfAbsent(ownerId, name, location, dest, note, category, rating, tags, "", "", null, null);
    }

    /** 新增收藏；若同一用户已收藏相同 (name, location) 则忽略并返回 null。 */
    public FavoriteRow insertIfAbsent(long ownerId, String name, String location, String dest,
                                      String note, String category, Double rating, String tags,
                                      String openingHours, String ticketInfo, Double lng, Double lat) {
        String id = "fav-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String nName = truncate(name, 200);
        String loc = truncate(location, 255);
        String d = truncate(dest, 128);
        String n = note == null ? "" : note.trim();
        String cat = truncate(category, 32);
        String tagStr = truncate(tags, 255);
        String oh = truncate(openingHours, 128);
        String tk = truncate(ticketInfo, 200);
        int rows = jdbc.update(
                "INSERT INTO favorite_place(id, owner_id, name, location, dest, note, category, rating, tags, opening_hours, ticket_info, lng, lat) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (owner_id, name, location) DO NOTHING",
                id, ownerId, nName, loc, d, n, cat, rating, tagStr, oh, tk, lng, lat);
        if (rows == 0) {
            return null;
        }
        return new FavoriteRow(id, nName, loc, d, n, cat, rating, tagStr, oh, tk, lng, lat, OffsetDateTime.now());
    }

    public boolean updateOwned(long ownerId, String id, String note, String openingHours, String ticketInfo,
                               String category, Double rating, String tags, Double lng, Double lat) {
        return jdbc.update(
                "UPDATE favorite_place SET note = ?, opening_hours = ?, ticket_info = ?, category = ?, " +
                        "rating = ?, tags = ?, lng = ?, lat = ? WHERE id = ? AND owner_id = ?",
                note == null ? "" : note.trim(),
                truncate(openingHours, 128),
                truncate(ticketInfo, 200),
                truncate(category, 32),
                rating,
                truncate(tags, 255),
                lng,
                lat,
                id,
                ownerId) > 0;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    public boolean deleteOwned(long ownerId, String id) {
        return jdbc.update("DELETE FROM favorite_place WHERE id = ? AND owner_id = ?", id, ownerId) > 0;
    }
}
