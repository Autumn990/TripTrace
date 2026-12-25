package com.travel.planner.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 行程每日消费明细持久化仓库（支持协作行程共享账单及 AA 付款人/分摊人）。 */
@Repository
public class TripExpenseRepository {

    public record ExpenseRow(
            String id,
            String tripId,
            long ownerId,
            int dayIndex,
            String expenseDate,
            String category,
            String title,
            BigDecimal amount,
            String note,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            String payerName,
            String splitMembers
    ) {
        public ExpenseRow(String id, String tripId, long ownerId, int dayIndex, String expenseDate,
                          String category, String title, BigDecimal amount, String note,
                          OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, tripId, ownerId, dayIndex, expenseDate, category, title, amount, note,
                    createdAt, updatedAt, null, null);
        }
    }

    private final JdbcTemplate jdbc;

    public TripExpenseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isInitialized(String tripId) {
        Boolean b = jdbc.query(
                "SELECT expenses_initialized FROM trip WHERE id = ?",
                (rs, n) -> rs.getBoolean(1),
                tripId).stream().findFirst().orElse(true);
        return Boolean.TRUE.equals(b);
    }

    /** 原子领取一次性初始化权；事务回滚会同时撤销该标记。 */
    public boolean claimInitialization(String tripId) {
        return jdbc.update("UPDATE trip SET expenses_initialized = TRUE WHERE id = ? AND expenses_initialized = FALSE", tripId) > 0;
    }

    public List<ExpenseRow> listByTrip(String tripId, long ownerId) {
        return jdbc.query(
                "SELECT id, trip_id, owner_id, day_index, expense_date, category, title, amount, note, " +
                        "payer_name, split_members, created_at, updated_at " +
                        "FROM trip_expense WHERE trip_id = ? ORDER BY day_index ASC, created_at ASC",
                (rs, n) -> mapRow(rs),
                tripId);
    }

    public Optional<ExpenseRow> findOwned(String tripId, String expenseId, long ownerId) {
        return jdbc.query(
                "SELECT id, trip_id, owner_id, day_index, expense_date, category, title, amount, note, " +
                        "payer_name, split_members, created_at, updated_at " +
                        "FROM trip_expense WHERE id = ? AND trip_id = ?",
                (rs, n) -> mapRow(rs),
                expenseId, tripId).stream().findFirst();
    }

    public ExpenseRow insert(String tripId, long ownerId, int dayIndex, String expenseDate,
                             String category, String title, double amount, String note) {
        return insert(tripId, ownerId, dayIndex, expenseDate, category, title,
                BigDecimal.valueOf(amount).setScale(2, java.math.RoundingMode.HALF_UP), note, null, null);
    }

    public ExpenseRow insert(String tripId, long ownerId, int dayIndex, String expenseDate,
                             String category, String title, BigDecimal amount, String note) {
        return insert(tripId, ownerId, dayIndex, expenseDate, category, title, amount, note, null, null);
    }

    public ExpenseRow insert(String tripId, long ownerId, int dayIndex, String expenseDate,
                             String category, String title, BigDecimal amount, String note,
                             String payerName, String splitMembers) {
        String id = "exp-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String d = expenseDate == null ? "" : truncate(expenseDate, 16);
        String cat = truncate(category, 32);
        String t = truncate(title, 160);
        String n = note == null ? "" : note.trim();
        String p = trimNullable(payerName, 64);
        String s = trimNullable(splitMembers, 500);
        jdbc.update(
                "INSERT INTO trip_expense(id, trip_id, owner_id, day_index, expense_date, category, title, amount, note, payer_name, split_members) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, tripId, ownerId, Math.max(1, dayIndex), d, cat, t, amount, n, p, s);
        return findOwned(tripId, id, ownerId).orElseThrow();
    }

    public boolean updateOwned(String tripId, String expenseId, long ownerId, int dayIndex, String expenseDate,
                               String category, String title, BigDecimal amount, String note) {
        return updateOwned(tripId, expenseId, ownerId, dayIndex, expenseDate, category, title, amount, note, null, null);
    }

    public boolean updateOwned(String tripId, String expenseId, long ownerId, int dayIndex, String expenseDate,
                               String category, String title, BigDecimal amount, String note,
                               String payerName, String splitMembers) {
        return jdbc.update(
                "UPDATE trip_expense SET day_index = ?, expense_date = ?, category = ?, title = ?, " +
                        "amount = ?, note = ?, payer_name = ?, split_members = ?, updated_at = now() " +
                        "WHERE id = ? AND trip_id = ?",
                Math.max(1, dayIndex),
                expenseDate == null ? "" : truncate(expenseDate, 16),
                truncate(category, 32),
                truncate(title, 160),
                amount,
                note == null ? "" : note.trim(),
                trimNullable(payerName, 64),
                trimNullable(splitMembers, 500),
                expenseId, tripId) > 0;
    }

    public boolean deleteOwned(String tripId, String expenseId, long ownerId) {
        return jdbc.update("DELETE FROM trip_expense WHERE id = ? AND trip_id = ?",
                expenseId, tripId) > 0;
    }

    private static ExpenseRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ExpenseRow(
                rs.getString("id"),
                rs.getString("trip_id"),
                rs.getLong("owner_id"),
                rs.getInt("day_index"),
                rs.getString("expense_date"),
                rs.getString("category"),
                rs.getString("title"),
                rs.getBigDecimal("amount"),
                rs.getString("note"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getString("payer_name"),
                rs.getString("split_members"));
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    private static String trimNullable(String s, int maxLen) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
