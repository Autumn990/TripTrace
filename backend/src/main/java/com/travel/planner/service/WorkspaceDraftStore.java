package com.travel.planner.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.TripPlan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 工作台临时行程草案存储：内存 LRU + PostgreSQL workspace_draft 持久化（按用户隔离）。
 * 服务重启或 LRU 淘汰后仍可从数据库恢复草案，并支持按会话 ID 恢复历史草案。
 */
@Component
public class WorkspaceDraftStore {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceDraftStore.class);

    public record DraftRecord(
            String draftId,
            Long ownerId,
            String sourceTripId,
            Integer sourceTripVersion,
            String sourcePostId,
            String conversationId,
            TripPlan plan,
            OffsetDateTime updatedAt
    ) {
        public DraftRecord(String draftId, Long ownerId, String sourceTripId, Integer sourceTripVersion,
                           TripPlan plan, OffsetDateTime updatedAt) {
            this(draftId, ownerId, sourceTripId, sourceTripVersion, null, null, plan, updatedAt);
        }

        public DraftRecord(String draftId, Long ownerId, String sourceTripId, Integer sourceTripVersion,
                           String sourcePostId, TripPlan plan, OffsetDateTime updatedAt) {
            this(draftId, ownerId, sourceTripId, sourceTripVersion, sourcePostId, null, plan, updatedAt);
        }
    }

    private final int maxSize;
    private final Map<String, DraftRecord> store;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public WorkspaceDraftStore(int maxSize) {
        this(maxSize, null, new ObjectMapper());
    }

    public WorkspaceDraftStore(int maxSize, JdbcTemplate jdbc, ObjectMapper mapper) {
        this.maxSize = Math.max(50, maxSize);
        this.jdbc = jdbc;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.store = new LinkedHashMap<>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, DraftRecord> eldest) {
                return size() > WorkspaceDraftStore.this.maxSize;
            }
        };
    }

    @Autowired
    public WorkspaceDraftStore(@Value("${travel.workspace.draft-cache-size:300}") int maxSize,
                               ObjectProvider<JdbcTemplate> jdbcProvider,
                               ObjectProvider<ObjectMapper> mapperProvider) {
        this(maxSize,
                jdbcProvider == null ? null : jdbcProvider.getIfAvailable(),
                mapperProvider == null ? new ObjectMapper() : mapperProvider.getIfAvailable());
    }

    public static String newDraftId() {
        return "dr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    public synchronized DraftRecord put(String draftId, Long ownerId, String sourceTripId, TripPlan plan) {
        return put(draftId, ownerId, sourceTripId, null, null, null, plan);
    }

    public synchronized DraftRecord put(String draftId, Long ownerId, String sourceTripId, Integer sourceTripVersion, TripPlan plan) {
        return put(draftId, ownerId, sourceTripId, sourceTripVersion, null, null, plan);
    }

    public synchronized DraftRecord put(String draftId, Long ownerId, String sourceTripId, Integer sourceTripVersion,
                                        String sourcePostId, TripPlan plan) {
        return put(draftId, ownerId, sourceTripId, sourceTripVersion, sourcePostId, null, plan);
    }

    public synchronized DraftRecord put(String draftId, Long ownerId, String sourceTripId, Integer sourceTripVersion,
                                        String sourcePostId, String conversationId, TripPlan plan) {
        String id = (draftId == null || draftId.isBlank()) ? newDraftId() : draftId.trim();
        DraftRecord rec = new DraftRecord(id, ownerId, sourceTripId, sourceTripVersion, sourcePostId,
                conversationId, plan, OffsetDateTime.now());
        store.put(id, rec);
        persistQuietly(rec);
        return rec;
    }

    public synchronized Optional<DraftRecord> find(String draftId) {
        if (draftId == null || draftId.isBlank()) {
            return Optional.empty();
        }
        String key = draftId.trim();
        DraftRecord mem = store.get(key);
        if (mem != null) {
            return Optional.of(mem);
        }
        Optional<DraftRecord> dbRec = loadFromDb(key);
        dbRec.ifPresent(r -> store.put(r.draftId(), r));
        return dbRec;
    }

    public synchronized Optional<DraftRecord> findLatestByConversation(String conversationId, long ownerId) {
        if (conversationId == null || conversationId.isBlank()) {
            return Optional.empty();
        }
        String conv = conversationId.trim();
        if (jdbc != null) {
            try {
                List<DraftRecord> rows = jdbc.query(
                        "SELECT draft_id, owner_id, conversation_id, source_trip_id, source_trip_version, source_post_id, plan_json, updated_at " +
                                "FROM workspace_draft WHERE conversation_id = ? AND owner_id = ? ORDER BY updated_at DESC LIMIT 1",
                        (rs, n) -> mapDbRow(rs),
                        conv, ownerId
                );
                if (!rows.isEmpty()) {
                    DraftRecord rec = rows.get(0);
                    store.put(rec.draftId(), rec);
                    return Optional.of(rec);
                }
            } catch (Exception e) {
                log.warn("按会话读取草案失败 conv={}: {}", conv, e.getMessage());
            }
        }
        return store.values().stream()
                .filter(r -> conv.equals(r.conversationId()) && r.ownerId() != null && r.ownerId() == ownerId)
                .findFirst();
    }

    public synchronized void remove(String draftId) {
        if (draftId == null) {
            return;
        }
        String key = draftId.trim();
        store.remove(key);
        if (jdbc != null) {
            try {
                jdbc.update("DELETE FROM workspace_draft WHERE draft_id = ?", key);
            } catch (Exception e) {
                log.warn("删除持久化草案失败 draftId={}: {}", key, e.getMessage());
            }
        }
    }

    private void persistQuietly(DraftRecord rec) {
        if (jdbc == null || rec.ownerId() == null || rec.plan() == null) {
            return;
        }
        try {
            String json = mapper.writeValueAsString(rec.plan());
            jdbc.update(
                    "INSERT INTO workspace_draft (draft_id, owner_id, conversation_id, source_trip_id, source_trip_version, source_post_id, plan_json, updated_at) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, NOW()) " +
                            "ON CONFLICT (draft_id) DO UPDATE SET conversation_id = COALESCE(EXCLUDED.conversation_id, workspace_draft.conversation_id), " +
                            "source_trip_id = EXCLUDED.source_trip_id, source_trip_version = EXCLUDED.source_trip_version, " +
                            "source_post_id = EXCLUDED.source_post_id, plan_json = EXCLUDED.plan_json, updated_at = NOW()",
                    rec.draftId(), rec.ownerId(), rec.conversationId(), rec.sourceTripId(),
                    rec.sourceTripVersion(), rec.sourcePostId(), json
            );
        } catch (Exception e) {
            log.warn("持久化工作台草案失败 draftId={}: {}", rec.draftId(), e.getMessage());
        }
    }

    private Optional<DraftRecord> loadFromDb(String draftId) {
        if (jdbc == null) {
            return Optional.empty();
        }
        try {
            List<DraftRecord> rows = jdbc.query(
                    "SELECT draft_id, owner_id, conversation_id, source_trip_id, source_trip_version, source_post_id, plan_json, updated_at " +
                            "FROM workspace_draft WHERE draft_id = ?",
                    (rs, n) -> mapDbRow(rs),
                    draftId
            );
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        } catch (Exception e) {
            log.warn("读取持久化草案失败 draftId={}: {}", draftId, e.getMessage());
            return Optional.empty();
        }
    }

    private DraftRecord mapDbRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        try {
            TripPlan plan = mapper.readValue(rs.getString("plan_json"), TripPlan.class);
            Integer ver = rs.getObject("source_trip_version") == null ? null : rs.getInt("source_trip_version");
            OffsetDateTime ts = rs.getObject("updated_at", OffsetDateTime.class);
            return new DraftRecord(
                    rs.getString("draft_id"),
                    rs.getLong("owner_id"),
                    rs.getString("source_trip_id"),
                    ver,
                    rs.getString("source_post_id"),
                    rs.getString("conversation_id"),
                    plan,
                    ts == null ? OffsetDateTime.now() : ts
            );
        } catch (Exception e) {
            throw new IllegalStateException("草案反序列化失败", e);
        }
    }
}
