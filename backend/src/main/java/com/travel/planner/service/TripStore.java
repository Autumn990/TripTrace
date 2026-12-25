package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 行程存储（内存版，重启后清空；可按需替换为数据库实现）。
 * <p>
 * 用 LinkedHashMap 的访问顺序实现 LRU：达到容量上限后淘汰最久未访问的行程，
 * 避免 map 只增不减导致内存随生成次数无限膨胀（B11 应急方案；彻底解决见阶段一落库）。
 * synchronized 覆盖 save/get 的复合操作，保证 LRU 顺序在并发读写下一致。
 */
@Component
public class TripStore {

    // 容量上限：默认 200 份行程，超出按 LRU 淘汰。可通过 travel.trip.cache-size 调整
    private final int maxSize;
    private final Map<String, TripPlan> store;

    public TripStore(@Value("${travel.trip.cache-size:200}") int maxSize) {
        this.maxSize = maxSize;
        // accessOrder=true：get 也会把条目移到末尾，实现真正的"最近最少使用"
        this.store = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, TripPlan> eldest) {
                return size() > TripStore.this.maxSize;
            }
        };
    }

    /** 生成 12 位短 ID（供内存临时行程与落库行程共用）。 */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /**
     * 保存游客临时行程并返回短 ID（登录用户行程不写入本缓存，防止删除后缓存残留泄露）。
     *
     * @param plan 待保存的行程
     * @return 12 位短 ID
     */
    public synchronized String save(TripPlan plan) {
        String id = newId();
        store.put(id, plan);
        return id;
    }

    /** 删除内存临时行程（防御性清理）。 */
    public synchronized void remove(String id) {
        if (id != null) {
            store.remove(id);
        }
    }


    /** 原子消费游客行程，避免并发认领请求同时获得同一份行程。 */
    public synchronized Optional<TripPlan> take(String id) {
        if (id == null) return Optional.empty();
        return Optional.ofNullable(store.remove(id));
    }

    /** 数据库事务失败时恢复被消费的游客行程；不覆盖并发新建的同 ID 项。 */
    public synchronized void restore(String id, TripPlan plan) {
        if (id != null && plan != null && !store.containsKey(id)) {
            store.put(id, plan);
        }
    }

    /**
     * 按 ID 读取行程（LRU 命中会刷新访问顺序）。
     *
     * @param id save 返回的行程 ID
     * @return 行程结构
     * @throws IllegalArgumentException 行程不存在、已过期或已被 LRU 淘汰
     */
    public synchronized TripPlan get(String id) {
        TripPlan plan = store.get(id);
        if (plan == null) {
            throw new IllegalArgumentException("行程不存在或已过期: " + id);
        }
        return plan;
    }
}
