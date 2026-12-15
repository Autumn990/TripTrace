package com.travel.planner.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 行程每日消费明细持久化仓库。 */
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
            double amount,
            String note,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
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

    public void markInitialized(String tripId) {
        jdbc.update("UPDATE trip SET expenses_initialized = TRUE WHERE id = ?", tripId);
    }

    public List<ExpenseRow> listByTrip(String tripId, long ownerId) {
        return jdbc.query(
                "SELECT id, trip_id, owner_id, day_index, expense_date, category, title, amount, note, created_at, updated_at " +
                        "FROM trip_expense WHERE trip_id = ? AND owner_id = ? ORDER BY day_index ASC, created_at ASC",
                (rs, n) -> mapRow(rs),
                tripId, ownerId);
    }

    public Optional<ExpenseRow> findOwned(String tripId, String expenseId, long ownerId) {
        return jdbc.query(
                "SELECT id, trip_id, owner_id, day_index, expense_date, category, title, amount, note, created_at, updated_at " +
                        "FROM trip_expense WHERE id = ? AND trip_id = ? AND owner_id = ?",
                (rs, n) -> mapRow(rs),
                expenseId, tripId, ownerId).stream().findFirst();
    }

    public ExpenseRow insert(String tripId, long ownerId, int dayIndex, String expenseDate,
                             String category, String title, double amount, String note) {
        String id = "exp-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String d = expenseDate == null ? "" : truncate(expenseDate, 16);
        String cat = truncate(category, 32);
        String t = truncate(title, 160);
        String n = note == null ? "" : note.trim();
        jdbc.update(
                "INSERT INTO trip_expense(id, trip_id, owner_id, day_index, expense_date, category, title, amount, note) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, tripId, ownerId, Math.max(1, dayIndex), d, cat, t, Math.max(0.0, amount), n);
        return findOwned(tripId, id, ownerId).orElseThrow();
    }

    public boolean updateOwned(String tripId, String expenseId, long ownerId, int dayIndex, String expenseDate,
                               String category, String title, double amount, String note) {
        return jdbc.update(
                "UPDATE trip_expense SET day_index = ?, expense_date = ?, category = ?, title = ?, " +
                        "amount = ?, note = ?, updated_at = now() WHERE id = ? AND trip_id = ? AND owner_id = ?",
                Math.max(1, dayIndex),
                expenseDate == null ? "" : truncate(expenseDate, 16),
                truncate(category, 32),
                truncate(title, 160),
                Math.max(0.0, amount),
                note == null ? "" : note.trim(),
                expenseId, tripId, ownerId) > 0;
    }

    public boolean deleteOwned(String tripId, String expenseId, long ownerId) {
        return jdbc.update("DELETE FROM trip_expense WHERE id = ? AND trip_id = ? AND owner_id = ?",
                expenseId, tripId, ownerId) > 0;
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
                rs.getDouble("amount"),
                rs.getString("note"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
