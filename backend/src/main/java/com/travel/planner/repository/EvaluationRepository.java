package com.travel.planner.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/** 双模型评测结果仓储（将 SQL 从 EvaluationService 下沉至 Repository 层）。 */
@Repository
public class EvaluationRepository {

    private final JdbcTemplate jdbc;

    public EvaluationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String model, String caseName, long latencyMs, double fieldComplete,
                       boolean constraintOk, int warningCount, boolean success) {
        jdbc.update("INSERT INTO eval_result(model, case_name, latency_ms, field_complete, constraint_ok, warning_count, success) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?)",
                model, caseName, latencyMs, fieldComplete, constraintOk, warningCount, success);
    }

    public List<Map<String, Object>> summaryByModel() {
        return jdbc.query("SELECT model, count(*) AS n, " +
                        "round(avg(latency_ms)) AS avg_latency, " +
                        "round(avg(field_complete)::numeric, 3) AS avg_complete, " +
                        "round(100.0*avg(CASE WHEN success THEN 1 ELSE 0 END), 1) AS success_rate, " +
                        "round(100.0*avg(CASE WHEN constraint_ok THEN 1 ELSE 0 END), 1) AS constraint_rate " +
                        "FROM eval_result GROUP BY model ORDER BY model",
                (rs, n) -> Map.<String, Object>of(
                        "model", rs.getString("model"),
                        "cases", rs.getLong("n"),
                        "avgLatencyMs", rs.getLong("avg_latency"),
                        "avgFieldComplete", rs.getDouble("avg_complete"),
                        "successRatePct", rs.getDouble("success_rate"),
                        "constraintSatisfactionPct", rs.getDouble("constraint_rate")));
    }
}
