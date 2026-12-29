package com.travel.planner.tools;

import com.travel.planner.model.AppUser;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.service.AmapService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 游迹（TripTrace）业务行动类 AI 工具集：
 * 1. save_favorite_place: 将用户想去的地点写入「收藏地点」
 * 2. calculate_route_distance: 计算两个景点/地点之间的距离与预计通勤耗时
 * 3. calculate_trip_budget: 确定性预算核算与超支预警
 * 4. get_hot_destinations: 查询站内实时热门城市榜单
 * 5. generate_trip_export: 生成当前用户行程的 PDF 下载与分享链接
 */
@Component
public class TripActionTools {

    private final JdbcTemplate jdbc;
    private final CurrentUser currentUser;
    private final UserRepository userRepository;
    private final AmapService amapService;

    public TripActionTools(
            JdbcTemplate jdbc,
            CurrentUser currentUser,
            UserRepository userRepository,
            AmapService amapService
    ) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.userRepository = userRepository;
        this.amapService = amapService;
    }

    @Tool(name = "save_favorite_place",
          description = "当用户明确要求收藏某个景点、餐厅或地点时调用，将该地点持久化保存到当前登录用户的「收藏地点」中。")
    public String saveFavoritePlace(
            @ToolParam(description = "地点名称，如：涩谷、灵隐寺、宽窄巷子") String name,
            @ToolParam(description = "所属城市名，如：东京、杭州、成都") String city,
            @ToolParam(description = "地点分类，仅限：人文古迹、自然风光、特色美食、休闲娱乐") String category,
            @ToolParam(description = "简短备注或推荐理由，可为空") String note
    ) {
        String username = currentUser.username().orElse(null);
        if (username == null) {
            return "当前为未登录游客状态，无法写入收藏，请提示用户先登录账号。";
        }
        AppUser user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            return "未找到当前用户信息，无法收藏。";
        }
        String spotName = truncate(name == null ? "" : name.trim(), 120);
        if (spotName.isEmpty()) {
            return "地点名称不能为空。";
        }
        String dest = truncate(city == null ? "" : city.trim(), 80);
        String loc = truncate(dest.isEmpty() ? spotName : dest + " · " + spotName, 200);
        String cat = normalizeCategory(category, spotName);
        String remark = truncate((note == null || note.isBlank()) ? "通过 AI 规划助手收藏" : note.trim(), 500);
        String id = "fav-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try {
            int inserted = jdbc.update(
                    "INSERT INTO favorite_place (id, owner_id, name, location, dest, note, category) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (owner_id, name, location) DO NOTHING",
                    id, user.id(), spotName, loc, dest, remark, cat
            );
            if (inserted > 0) {
                return String.format("已成功将「%s」（%s / %s）保存到用户的收藏地点中。", spotName, dest.isEmpty() ? "未指定城市" : dest, cat);
            }
            return String.format("「%s」已在用户的收藏地点中，无需重复添加。", spotName);
        } catch (Exception e) {
            return "收藏失败：" + e.getMessage();
        }
    }

    @Tool(name = "calculate_route_distance",
          description = "计算两个景点或地址之间的地理距离（公里）与预计打车/公共交通耗时，用于校验行程路线是否顺路、避免赶场。")
    public String calculateRouteDistance(
            @ToolParam(description = "起点名称或地址，建议带上城市名，如：杭州灵隐寺") String origin,
            @ToolParam(description = "终点名称或地址，建议带上城市名，如：杭州西溪湿地") String destination
    ) {
        if (origin == null || origin.isBlank() || destination == null || destination.isBlank()) {
            return "起点和终点不能为空。";
        }
        try {
            Map<String, Object> g1 = amapService.geocode(origin.trim());
            Map<String, Object> g2 = amapService.geocode(destination.trim());
            Double lng1 = toDouble(g1.get("lng"));
            Double lat1 = toDouble(g1.get("lat"));
            Double lng2 = toDouble(g2.get("lng"));
            Double lat2 = toDouble(g2.get("lat"));
            if (lng1 == null || lat1 == null || lng2 == null || lat2 == null) {
                return "未能解析出完整坐标，请提供更具体的地址。";
            }
            double km = haversineKm(lat1, lng1, lat2, lng2);
            double roadKm = Math.round(km * 1.25 * 10.0) / 10.0;
            int taxiMin = Math.max(8, (int) Math.round(roadKm / 26.0 * 60.0));
            int transitMin = Math.max(15, (int) Math.round(roadKm / 16.0 * 60.0));
            String advice = roadKm <= 3.0 ? "距离很近，适合步行或短途骑行/打车，顺路。"
                    : roadKm <= 12.0 ? "同城常规通勤距离，建议预留 30~45 分钟交通时间。"
                    : "跨区较远，建议安排在同一天的不同半天，避免频繁折返。";
            return String.format("从「%s」到「%s」：直线距离约 %.1f km，预估路程约 %.1f km；打车约 %d 分钟，公共交通约 %d 分钟。建议：%s",
                    origin.trim(), destination.trim(), km, roadKm, taxiMin, transitMin, advice);
        } catch (Exception e) {
            return "距离估算失败（可能为海外地址或地理编码未命中）：" + e.getMessage();
        }
    }

    @Tool(name = "calculate_trip_budget",
          description = "对行程的住宿、交通、餐饮、门票及其他费用进行确定性精确核算，计算总花费、人均花费及是否超出预算上限。")
    public String calculateTripBudget(
            @ToolParam(description = "同行人数（正整数）") Integer travelers,
            @ToolParam(description = "计划总预算上限（元），无上限传 0") Double budgetLimit,
            @ToolParam(description = "住宿总费用（元）") Double hotelCost,
            @ToolParam(description = "交通总费用（元）") Double transportCost,
            @ToolParam(description = "餐饮总费用（元）") Double foodCost,
            @ToolParam(description = "门票与体验总费用（元）") Double ticketCost,
            @ToolParam(description = "其他备用费用（元）") Double otherCost
    ) {
        int people = (travelers == null || travelers < 1) ? 1 : travelers;
        double hotel = safeAmt(hotelCost);
        double transport = safeAmt(transportCost);
        double food = safeAmt(foodCost);
        double ticket = safeAmt(ticketCost);
        double other = safeAmt(otherCost);
        double total = Math.round((hotel + transport + food + ticket + other) * 100.0) / 100.0;
        double perPerson = Math.round((total / people) * 100.0) / 100.0;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("预算核算结果（%d 人同行）：预计总花费 ¥%.0f，人均 ¥%.0f（住宿 ¥%.0f / 交通 ¥%.0f / 餐饮 ¥%.0f / 门票 ¥%.0f / 其他 ¥%.0f）。",
                people, total, perPerson, hotel, transport, food, ticket, other));
        if (budgetLimit != null && budgetLimit > 0) {
            double diff = budgetLimit - total;
            if (diff >= 0) {
                sb.append(String.format(" 计划总预算 ¥%.0f，当前在预算内，结余 ¥%.0f（使用率 %.1f%%）。",
                        budgetLimit, diff, total / budgetLimit * 100.0));
            } else {
                sb.append(String.format(" 预警：超出计划总预算 ¥%.0f，建议优先压缩住宿或餐饮档次。", Math.abs(diff)));
            }
        }
        return sb.toString();
    }

    @Tool(name = "get_hot_destinations",
          description = "查询游迹平台当前实时热门目的地榜单（含管理员置顶与站内热度排序），当用户询问最近热门去处或求推荐城市时调用。")
    public String getHotDestinations(
            @ToolParam(description = "区域筛选：全部、国内 或 国际") String region
    ) {
        try {
            String r = region == null ? "" : region.trim();
            List<Map<String, Object>> rows;
            if ("国内".equals(r) || "国际".equals(r)) {
                rows = jdbc.queryForList(
                        "SELECT name, region, subtitle, recommended_days, budget_per_person, heat_score, is_pinned FROM destinations WHERE is_active = TRUE AND region = ? ORDER BY is_pinned DESC, heat_score DESC LIMIT 6",
                        r
                );
            } else {
                rows = jdbc.queryForList(
                        "SELECT name, region, subtitle, recommended_days, budget_per_person, heat_score, is_pinned FROM destinations WHERE is_active = TRUE ORDER BY is_pinned DESC, heat_score DESC LIMIT 6"
                );
            }
            if (rows.isEmpty()) {
                return "当前暂无上架的热门目的地数据。";
            }
            StringBuilder sb = new StringBuilder("当前游迹站内实时热门目的地榜单：\n");
            int idx = 1;
            for (Map<String, Object> row : rows) {
                boolean pinned = Boolean.TRUE.equals(row.get("is_pinned"));
                sb.append(String.format("%d. %s（%s%s）— %s，建议 %s，人均约 ¥%s，站内热度 %s\n",
                        idx++, row.get("name"), row.get("region"), pinned ? "·置顶" : "",
                        row.get("subtitle"), row.get("recommended_days"),
                        row.get("budget_per_person"), row.get("heat_score")));
            }
            return sb.toString();
        } catch (Exception e) {
            return "查询热门目的地失败：" + e.getMessage();
        }
    }

    @Tool(name = "generate_trip_export",
          description = "为当前登录用户的已保存行程生成 PDF 行程单下载链接与只读分享链接。当用户要求导出某份行程为 PDF 或分享行程时调用。")
    public String generateTripExport(
            @ToolParam(description = "目的地或行程标题关键词（可为空，为空则默认取最近保存的一份行程）") String keyword
    ) {
        String username = currentUser.username().orElse(null);
        if (username == null) {
            return "当前未登录，请先登录后再导出行程单 PDF。";
        }
        AppUser user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            return "未找到当前用户信息。";
        }
        try {
            String kw = keyword == null ? "" : keyword.trim();
            List<Map<String, Object>> rows;
            if (kw.isEmpty()) {
                rows = jdbc.queryForList(
                        "SELECT t.id, t.title, t.destination, t.share_token FROM trip t " +
                                "WHERE t.owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = t.id AND m.user_id = ?) " +
                                "ORDER BY t.updated_at DESC LIMIT 1",
                        user.id(), user.id()
                );
            } else {
                String like = "%" + kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                rows = jdbc.queryForList(
                        "SELECT t.id, t.title, t.destination, t.share_token FROM trip t " +
                                "WHERE (t.owner_id = ? OR EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id = t.id AND m.user_id = ?)) " +
                                "AND (t.title ILIKE ? ESCAPE '\\' OR t.destination ILIKE ? ESCAPE '\\') " +
                                "ORDER BY t.updated_at DESC LIMIT 1",
                        user.id(), user.id(), like, like
                );
            }
            if (rows.isEmpty()) {
                return "未在你的「我的行程」中找到匹配的已保存行程，请先点击「保存至我的行程」后再导出 PDF。";
            }
            Map<String, Object> trip = rows.get(0);
            String title = String.valueOf(trip.get("title") != null ? trip.get("title") : trip.get("destination"));
            Object shareToken = trip.get("share_token");
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("已找到行程「%s」，请前往「我的行程 → 行程详情」点击「导出 PDF」或「导出日历」获取文件。", title));
            if (shareToken != null && !String.valueOf(shareToken).isBlank()) {
                sb.append(String.format("\n- 免登录只读分享链接：/share/%s", shareToken));
            }
            return sb.toString();
        } catch (Exception e) {
            return "生成导出链接失败：" + e.getMessage();
        }
    }

    private static String normalizeCategory(String category, String spotName) {
        String c = category == null ? "" : category.trim();
        if (List.of("人文古迹", "自然风光", "特色美食", "休闲娱乐").contains(c)) return c;
        if (spotName.matches(".*(寺|庙|塔|宫|故居|古迹|博物馆|城|陵).*")) return "人文古迹";
        if (spotName.matches(".*(食|菜|面|馆|餐厅|小吃|咖啡|夜市).*")) return "特色美食";
        if (spotName.matches(".*(湖|山|公园|海|岛|湿地|峡谷|花).*")) return "自然风光";
        return "休闲娱乐";
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    private static double safeAmt(Double v) {
        return (v == null || v < 0) ? 0.0 : v;
    }

    private static Double toDouble(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return null; }
    }

    private static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
