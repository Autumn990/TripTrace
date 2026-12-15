package com.travel.planner.repository;

import com.travel.planner.dto.KnowledgeOverviewVO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/** 攻略向量库元数据统计与管理仓储（将 SQL 从 KnowledgeController 下沉到 Repository 层）。 */
@Repository
public class KnowledgeRepository {

    private final JdbcTemplate jdbc;

    public KnowledgeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<KnowledgeOverviewVO.DocumentSummary> listDocuments() {
        try {
            return jdbc.query(
                    "SELECT metadata->>'source' AS src, count(*) AS n FROM vector_store " +
                            "GROUP BY metadata->>'source' ORDER BY n DESC",
                    (rs, n) -> new KnowledgeOverviewVO.DocumentSummary(
                            rs.getString("src") == null ? "未知来源" : rs.getString("src"),
                            rs.getLong("n")));
        } catch (Exception e) {
            return List.of();
        }
    }

    public long totalChunks() {
        try {
            Long count = jdbc.queryForObject("SELECT count(*) FROM vector_store", Long.class);
            return count == null ? 0L : count;
        } catch (Exception e) {
            return 0L;
        }
    }

    public boolean existsBySource(String source) {
        try {
            Integer n = jdbc.queryForObject(
                    "SELECT count(*) FROM vector_store WHERE metadata->>'source' = ?",
                    Integer.class, source);
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public int deleteBySource(String source) {
        return jdbc.update("DELETE FROM vector_store WHERE metadata->>'source' = ?", source);
    }
}
