package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 行前预约与行李待办清单服务（首次打开自动从行程提取预约项并生成默认清单）。 */
@Service
public class TripChecklistService {

    private final JdbcTemplate jdbc;
    private final TripRepository tripRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;

    public TripChecklistService(JdbcTemplate jdbc,
                                TripRepository tripRepository,
                                CurrentUser currentUser,
                                AuthService authService) {
        this.jdbc = jdbc;
        this.tripRepository = tripRepository;
        this.currentUser = currentUser;
        this.authService = authService;
    }

    @Transactional
    public List<Map<String, Object>> listOrSeed(String tripId) {
        long uid = requireUserId();
        TripPlan plan = loadAccessiblePlan(tripId, uid);
        List<Map<String, Object>> existing = queryItems(tripId);
        if (!existing.isEmpty()) {
            return existing;
        }
        // 原子抢占初始化标记：避免并发重复生成默认项，也避免用户清空全部待办后再次打开自动复活
        int claimed = jdbc.update(
                "UPDATE trip SET checklist_initialized = TRUE WHERE id = ? AND checklist_initialized = FALSE",
                tripId
        );
        if (claimed == 1) {
            List<SeedItem> seeds = buildSeedsFromPlan(plan);
            int order = 0;
            for (SeedItem s : seeds) {
                String id = "chk-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                jdbc.update(
                        "INSERT INTO trip_checklist_item (id, trip_id, category, title, checked, sort_order) VALUES (?, ?, ?, ?, FALSE, ?)",
                        id, tripId, s.category(), truncate(s.title(), 200), order++
                );
            }
        }
        return queryItems(tripId);
    }

    @Transactional
    public List<Map<String, Object>> addItem(String tripId, String category, String title) {
        long uid = requireUserId();
        loadAccessiblePlan(tripId, uid);
        jdbc.update("UPDATE trip SET checklist_initialized = TRUE WHERE id = ? AND checklist_initialized = FALSE", tripId);
        String cleanTitle = title == null ? "" : title.trim();
        if (cleanTitle.isEmpty()) {
            throw new IllegalArgumentException("请填写待办内容");
        }
        String cleanCat = (category == null || category.isBlank()) ? "行前准备" : category.trim();
        Integer maxOrder = jdbc.queryForObject(
                "SELECT COALESCE(MAX(sort_order), -1) FROM trip_checklist_item WHERE trip_id = ?",
                Integer.class, tripId);
        String id = "chk-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update(
                "INSERT INTO trip_checklist_item (id, trip_id, category, title, checked, sort_order) VALUES (?, ?, ?, ?, FALSE, ?)",
                id, tripId, truncate(cleanCat, 32), truncate(cleanTitle, 200), (maxOrder == null ? 0 : maxOrder + 1)
        );
        return queryItems(tripId);
    }

    public List<Map<String, Object>> updateItem(String tripId, String itemId, Boolean checked, String title, String category) {
        long uid = requireUserId();
        loadAccessiblePlan(tripId, uid);
        if (checked != null) {
            jdbc.update("UPDATE trip_checklist_item SET checked = ? WHERE id = ? AND trip_id = ?", checked, itemId, tripId);
        }
        if (title != null && !title.trim().isEmpty()) {
            jdbc.update("UPDATE trip_checklist_item SET title = ? WHERE id = ? AND trip_id = ?", truncate(title, 200), itemId, tripId);
        }
        if (category != null && !category.trim().isEmpty()) {
            jdbc.update("UPDATE trip_checklist_item SET category = ? WHERE id = ? AND trip_id = ?", truncate(category, 32), itemId, tripId);
        }
        return queryItems(tripId);
    }

    public List<Map<String, Object>> deleteItem(String tripId, String itemId) {
        long uid = requireUserId();
        loadAccessiblePlan(tripId, uid);
        jdbc.update("DELETE FROM trip_checklist_item WHERE id = ? AND trip_id = ?", itemId, tripId);
        return queryItems(tripId);
    }

    private record SeedItem(String category, String title) {}

    private static List<SeedItem> buildSeedsFromPlan(TripPlan plan) {
        List<SeedItem> seeds = new ArrayList<>();
        if (plan != null && plan.dayPlans() != null) {
            for (TripPlan.DayPlan day : plan.dayPlans()) {
                if (day == null || day.items() == null) continue;
                for (TripPlan.Item item : day.items()) {
                    if (item == null) continue;
                    String text = ((item.tip() == null ? "" : item.tip()) + " " + (item.description() == null ? "" : item.description()));
                    if (text.contains("预约") || text.contains("门票") || text.contains("提前")
                            || text.contains("签证") || text.contains("护照")) {
                        seeds.add(new SeedItem("预约购票", "核实并预约：" + (item.title() == null ? "景点" : item.title())));
                        if (seeds.size() >= 6) break;
                    }
                }
                if (seeds.size() >= 6) break;
            }
        }
        seeds.add(new SeedItem("证件票务", "身份证 / 护照及电子订单截图备份"));
        seeds.add(new SeedItem("出行装备", "充电宝、转换插头与数据线"));
        seeds.add(new SeedItem("衣物洗护", "按目的地天气准备换洗衣物与雨具"));
        seeds.add(new SeedItem("常备药品", "创可贴、肠胃药与晕车药"));
        return seeds;
    }

    private List<Map<String, Object>> queryItems(String tripId) {
        return jdbc.queryForList(
                "SELECT id, trip_id AS \"tripId\", category, title, checked, sort_order AS \"sortOrder\", created_at AS \"createdAt\" " +
                        "FROM trip_checklist_item WHERE trip_id = ? ORDER BY checked ASC, sort_order ASC, created_at ASC",
                tripId
        );
    }

    private TripPlan loadAccessiblePlan(String tripId, long uid) {
        return tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> tripRepository.existsById(tripId)
                        ? new ForbiddenException("无权访问该行程")
                        : new ResourceNotFoundException("行程不存在"));
    }

    private long requireUserId() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(u);
    }

    private static String truncate(String s, int maxLen) {
        String t = s == null ? "" : s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
