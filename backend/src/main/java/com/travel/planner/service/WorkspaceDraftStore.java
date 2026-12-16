package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 工作台临时行程草案缓存（内存 LRU，按用户隔离，与正式落库行程表解耦）。
 * 用户确认满意并点击「保存至我的行程」前，所有多轮生成的草案仅暂存于此，不污染「我的行程」。
 */
@Component
public class WorkspaceDraftStore {

    public record DraftRecord(
            String draftId,
            Long ownerId,
            String sourceTripId,
            TripPlan plan,
            OffsetDateTime updatedAt
    ) {
    }

    private final int maxSize;
    private final Map<String, DraftRecord> store;

    public WorkspaceDraftStore(@Value("${travel.workspace.draft-cache-size:300}") int maxSize) {
        this.maxSize = Math.max(50, maxSize);
        this.store = new LinkedHashMap<>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, DraftRecord> eldest) {
                return size() > WorkspaceDraftStore.this.maxSize;
            }
        };
    }

    public static String newDraftId() {
        return "dr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    public synchronized DraftRecord put(String draftId, Long ownerId, String sourceTripId, TripPlan plan) {
        String id = (draftId == null || draftId.isBlank()) ? newDraftId() : draftId.trim();
        DraftRecord rec = new DraftRecord(id, ownerId, sourceTripId, plan, OffsetDateTime.now());
        store.put(id, rec);
        return rec;
    }

    public synchronized Optional<DraftRecord> find(String draftId) {
        if (draftId == null || draftId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(draftId.trim()));
    }

    public synchronized void remove(String draftId) {
        if (draftId != null) {
            store.remove(draftId.trim());
        }
    }
}
