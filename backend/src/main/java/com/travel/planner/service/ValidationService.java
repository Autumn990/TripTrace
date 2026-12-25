package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 行程可行性校验器与坐标回填器：纯 Java 确定性逻辑。
 * <p>
 * 覆盖六类风险校验：
 * ① 时段格式、跨午夜兼容与同日时段重叠；
 * ② dayPlans 数量 vs 请求天数 / plan.days 与 dayIndex 连续性/唯一性；
 * ③ 负数费用拦截、条目费用之和 vs 预算明细 vs 预估总额 vs 用户预算上限；
 * ④ 单日条目过密（>8 项）；
 * ⑤ 按时间排序后的同日相邻景点空间距离与转场时间冲突（复用或并发回填高德坐标）。
 */
@Service
public class ValidationService {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("(\\d+)");
    private static final int MAX_ENRICH_ITEMS_PER_TRIP = 24;

    private final AmapService amapService;

    public ValidationService() {
        this.amapService = null;
    }

    @Autowired
    public ValidationService(AmapService amapService) {
        this.amapService = amapService;
    }

    /** 兼容三参调用。 */
    public List<String> validate(TripPlan plan, Double userBudget, boolean perPerson) {
        return validate(plan, userBudget, perPerson, null);
    }

    /** 完整校验行程，返回风险提示列表（空列表表示未发现问题）。 */
    public List<String> validate(TripPlan plan, Double userBudget, boolean perPerson, Integer expectedDays) {
        List<String> warnings = new ArrayList<>();
        if (plan == null) {
            return warnings;
        }
        checkDayCount(plan, expectedDays, warnings);
        checkTimeOverlap(plan, warnings);
        checkBudget(plan, userBudget, perPerson, warnings);
        checkDensity(plan, warnings);
        checkSpatialFeasibility(plan, warnings);
        return warnings;
    }

    /**
     * 并发回填缺失的景点经纬度（lng/lat）与预计耗时（durationMinutes）。
     * 未配置高德 Key 或地理编码失败时静默跳过，绝不阻塞主流程。
     */
    public TripPlan enrichCoordinatesAndDuration(TripPlan plan) {
        if (plan == null || plan.dayPlans() == null || plan.dayPlans().isEmpty()) {
            return plan;
        }
        boolean canGeocode = amapService != null && amapService.isConfigured();
        String city = plan.destination() == null ? "" : plan.destination().trim();

        Map<String, double[]> coordCache = new ConcurrentHashMap<>();
        if (canGeocode) {
            List<String> pendingQueries = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            outer:
            for (TripPlan.DayPlan day : plan.dayPlans()) {
                if (day == null || day.items() == null) {
                    continue;
                }
                for (TripPlan.Item item : day.items()) {
                    if (item == null || (item.lng() != null && item.lat() != null)) {
                        continue;
                    }
                    String loc = pickLocationText(item);
                    if (loc == null) {
                        continue;
                    }
                    String q = buildGeocodeQuery(city, loc);
                    if (seen.add(q)) {
                        pendingQueries.add(q);
                        if (pendingQueries.size() >= MAX_ENRICH_ITEMS_PER_TRIP) {
                            break outer;
                        }
                    }
                }
            }
            if (!pendingQueries.isEmpty()) {
                try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
                    List<CompletableFuture<Void>> futures = pendingQueries.stream()
                            .map(q -> CompletableFuture.runAsync(() -> {
                                double[] c = tryGeocodeQuery(q);
                                if (c != null) {
                                    coordCache.put(q, c);
                                }
                            }, exec))
                            .toList();
                    try {
                        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                                .get(6, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception timeoutOrFail) {
                        futures.forEach(f -> f.cancel(true));
                    }
                } catch (Exception ignored) {
                }
            }
        }

        List<TripPlan.DayPlan> newDays = new ArrayList<>(plan.dayPlans().size());
        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day == null || day.items() == null) {
                newDays.add(day);
                continue;
            }
            List<TripPlan.Item> newItems = new ArrayList<>(day.items().size());
            for (TripPlan.Item item : day.items()) {
                if (item == null) {
                    continue;
                }
                Double lng = item.lng();
                Double lat = item.lat();
                if (lng == null || lat == null) {
                    String loc = pickLocationText(item);
                    if (loc != null) {
                        double[] c = coordCache.get(buildGeocodeQuery(city, loc));
                        if (c != null) {
                            lat = c[0];
                            lng = c[1];
                        }
                    }
                }
                Integer duration = item.durationMinutes();
                if (duration == null && item.time() != null) {
                    long[] interval = parseInterval(item.time());
                    if (interval != null) {
                        duration = (int) Math.max(1L, (interval[1] - interval[0]) / 60L);
                    }
                }
                newItems.add(item.withIdAndCoords(item.id(), lng, lat, duration));
            }
            newDays.add(new TripPlan.DayPlan(day.dayIndex(), day.theme(), newItems));
        }

        return new TripPlan(plan.title(), plan.destination(), plan.days(), plan.travelers(),
                plan.budgetEstimate(), plan.summary(), newDays, plan.budgetBreakdown(), plan.tips(),
                plan.degraded(), plan.warnings(), plan.startDate(), plan.budgetLimit(),
                plan.budgetPerPerson(), plan.pace(), plan.interests());
    }

    /** 校验 dayPlans 数量与请求天数/plan.days 一致性，以及 dayIndex 唯一性。 */
    private void checkDayCount(TripPlan plan, Integer expectedDays, List<String> warnings) {
        if (plan.dayPlans() == null) {
            return;
        }
        int actual = plan.dayPlans().size();
        if (expectedDays != null && expectedDays > 0 && actual != expectedDays) {
            warnings.add("行程天数不一致：请求为 " + expectedDays + " 天，实际生成 " + actual + " 天。");
        } else if (plan.days() != null && actual != plan.days()) {
            warnings.add("行程天数不一致：计划为 " + plan.days() + " 天，实际生成 " + actual + " 天。");
        }
        Set<Integer> seenDays = new HashSet<>();
        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day != null && day.dayIndex() != null) {
                if (day.dayIndex() < 1) {
                    warnings.add("存在无效的行程天数编号：第 " + day.dayIndex() + " 天。");
                } else if (!seenDays.add(day.dayIndex())) {
                    warnings.add("行程存在重复的天数编号：第 " + day.dayIndex() + " 天。");
                }
            }
        }
    }

    /** 解析 HH:mm-HH:mm（支持跨午夜时段如 22:00-01:00），检测同日时段重叠与格式错误。 */
    private void checkTimeOverlap(TripPlan plan, List<String> warnings) {
        if (plan.dayPlans() == null) {
            return;
        }
        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day == null || day.items() == null) {
                continue;
            }
            List<long[]> intervals = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            for (TripPlan.Item item : day.items()) {
                if (item == null || item.time() == null || item.time().isBlank()) {
                    continue;
                }
                long[] interval = parseInterval(item.time());
                if (interval == null) {
                    warnings.add("第 " + day.dayIndex() + " 天「" + safe(item.title())
                            + "」时间段格式无法解析（应为 HH:mm-HH:mm）：" + item.time());
                    continue;
                }
                for (int i = 0; i < intervals.size(); i++) {
                    long[] other = intervals.get(i);
                    if (Math.max(interval[0], other[0]) < Math.min(interval[1], other[1])) {
                        warnings.add("第 " + day.dayIndex() + " 天「" + safe(titles.get(i))
                                + "」与「" + safe(item.title()) + "」时间段重叠。");
                    }
                }
                intervals.add(interval);
                titles.add(item.title() == null ? "" : item.title());
            }
        }
    }

    /**
     * 解析 "HH:mm-HH:mm" 为 [startSeconds, endSeconds]，失败返回 null。
     * 兼容跨午夜夜间活动（如 22:00-01:00 -> [79200, 90000]）。
     */
    static long[] parseInterval(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String[] parts = text.trim().split("-", 2);
        if (parts.length != 2) {
            return null;
        }
        try {
            LocalTime start = LocalTime.parse(parts[0].trim());
            LocalTime end = LocalTime.parse(parts[1].trim());
            long s = start.toSecondOfDay();
            long e = end.toSecondOfDay();
            if (e == s) {
                return null;
            }
            if (e < s) {
                // 夜间跨午夜（仅放行 18:00 后开始且次日 06:00 前结束的合理跨夜时段）
                if (s >= 18 * 3600L && e <= 6 * 3600L) {
                    e += 24 * 3600L;
                } else {
                    return null;
                }
            }
            return new long[]{s, e};
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** 校验负数费用、条目费用汇总 vs 分项预算 vs 预估总额 vs 用户预算上限。 */
    private void checkBudget(TripPlan plan, Double userBudget, boolean perPerson, List<String> warnings) {
        if (plan.budgetEstimate() != null && plan.budgetEstimate() < 0) {
            warnings.add("行程预估总费用为负数（" + plan.budgetEstimate() + " 元），请核对。");
        }
        TripPlan.BudgetBreakdown b = plan.budgetBreakdown();
        double breakdownSum = 0;
        if (b != null) {
            List<Double> parts = java.util.stream.Stream.of(b.accommodation(), b.food(), b.transport(),
                    b.tickets(), b.other()).filter(Objects::nonNull).toList();
            if (parts.stream().anyMatch(v -> v < 0)) {
                warnings.add("预算明细中存在负数金额，请核对。");
            }
            breakdownSum = parts.stream().mapToDouble(Double::doubleValue).sum();
            if (plan.budgetEstimate() != null && plan.budgetEstimate() > 0 && breakdownSum > 0) {
                double diff = breakdownSum - plan.budgetEstimate();
                if (Math.abs(diff) / Math.max(1, plan.budgetEstimate()) > 0.15) {
                    warnings.add("预算明细合计（" + (int) breakdownSum + " 元）与预估总额（"
                            + plan.budgetEstimate().intValue() + " 元）差异超过 15%，请核对。");
                }
            }
        }

        // 核对每日条目费用之和与总预算偏差
        double itemsCostSum = 0;
        boolean hasNegativeItemCost = false;
        if (plan.dayPlans() != null) {
            for (TripPlan.DayPlan day : plan.dayPlans()) {
                if (day == null || day.items() == null) {
                    continue;
                }
                for (TripPlan.Item item : day.items()) {
                    if (item != null && item.cost() != null) {
                        if (item.cost() < 0) {
                            hasNegativeItemCost = true;
                        } else {
                            itemsCostSum += item.cost();
                        }
                    }
                }
            }
        }
        if (hasNegativeItemCost) {
            warnings.add("行程条目中存在负数费用，请修正。");
        }
        double refTotal = breakdownSum > 0 ? breakdownSum : (plan.budgetEstimate() != null ? plan.budgetEstimate() : 0);
        if (itemsCostSum > 0 && refTotal > 0 && itemsCostSum > refTotal * 1.35) {
            warnings.add("每日活动条目费用之和（" + (int) itemsCostSum + " 元）显著高于预估总额（"
                    + (int) refTotal + " 元），请核对预算是否低估。");
        }

        Double effectiveBudget = userBudget != null ? userBudget : plan.budgetLimit();
        boolean effectivePerPerson = userBudget != null ? perPerson
                : (plan.budgetPerPerson() == null || plan.budgetPerPerson());
        double compareAmount = Math.max(refTotal, itemsCostSum);
        if (effectiveBudget != null && effectiveBudget > 0 && compareAmount > 0) {
            int headcount = parseHeadcount(plan.travelers());
            double effectiveTotal = effectivePerPerson ? effectiveBudget * headcount : effectiveBudget;
            if (compareAmount > effectiveTotal * 1.2) {
                warnings.add("行程预估费用（" + (int) compareAmount + " 元）超出预算上限（"
                        + (int) effectiveTotal + " 元，按 " + headcount + " 人计），建议精简或调整住宿餐饮档次。");
            }
        }
    }

    /** 从人数文本（如 "2人" / "2大人1小孩" / "一家三口"）中解析总人数，默认 1。 */
    public static int parseHeadcount(String travelers) {
        if (travelers == null || travelers.isBlank()) {
            return 1;
        }
        Matcher m = NUMBER_PATTERN.matcher(travelers);
        int sum = 0;
        while (m.find()) {
            try {
                sum += Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        if (sum > 0) {
            return Math.min(sum, 20);
        }
        if (travelers.contains("三")) return 3;
        if (travelers.contains("四")) return 4;
        if (travelers.contains("两") || travelers.contains("双") || travelers.contains("情侣")) return 2;
        return 1;
    }

    /** 单日条目 >8 提示行程过密。 */
    private void checkDensity(TripPlan plan, List<String> warnings) {
        if (plan.dayPlans() == null) {
            return;
        }
        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day != null && day.items() != null && day.items().size() > 8) {
                warnings.add("第 " + day.dayIndex() + " 天安排了 " + day.items().size()
                        + " 项活动，行程偏紧，建议适当精简。");
            }
        }
    }

    /** 同日按时间序排列后的相邻景点空间距离校验（优先复用条目已有坐标，缺失时再查高德缓存）。 */
    private void checkSpatialFeasibility(TripPlan plan, List<String> warnings) {
        if (plan.dayPlans() == null) {
            return;
        }
        boolean canGeocode = amapService != null && amapService.isConfigured();
        String city = plan.destination() == null ? "" : plan.destination().trim();

        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day == null || day.items() == null || day.items().size() < 2) {
                continue;
            }
            record TimedItem(TripPlan.Item item, long[] interval, int order) {}
            List<TimedItem> sorted = new ArrayList<>();
            for (int idx = 0; idx < day.items().size(); idx++) {
                TripPlan.Item item = day.items().get(idx);
                if (item != null) {
                    sorted.add(new TimedItem(item, parseInterval(item.time()), idx));
                }
            }
            sorted.sort(Comparator.comparingLong((TimedItem ti) -> ti.interval() == null ? Long.MAX_VALUE : ti.interval()[0])
                    .thenComparingInt(TimedItem::order));

            double[] prevCoord = null;
            long[] prevTime = null;
            String prevTitle = null;
            int geocodedCount = 0;

            for (TimedItem ti : sorted) {
                TripPlan.Item item = ti.item();
                double[] coord = null;
                if (item.lat() != null && item.lng() != null) {
                    coord = new double[]{item.lat(), item.lng()};
                } else if (canGeocode && geocodedCount < 6) {
                    String loc = pickLocationText(item);
                    if (loc != null) {
                        coord = tryGeocodeQuery(buildGeocodeQuery(city, loc));
                        if (coord != null) {
                            geocodedCount++;
                        }
                    }
                }
                if (coord != null) {
                    if (prevCoord != null) {
                        double km = haversineKm(prevCoord[0], prevCoord[1], coord[0], coord[1]);
                        long gapMin = (prevTime != null && ti.interval() != null)
                                ? Math.max(0L, (ti.interval()[0] - prevTime[1]) / 60L)
                                : 60L;
                        if (km > 35.0 && gapMin < 45) {
                            warnings.add("第 " + day.dayIndex() + " 天「" + safe(prevTitle) + "」到「"
                                    + safe(item.title()) + "」直线距离约 " + Math.round(km)
                                    + " 公里，转场时间可能不足，建议调整顺路顺序。");
                        }
                    }
                    prevCoord = coord;
                    prevTime = ti.interval();
                    prevTitle = item.title();
                }
            }
        }
    }

    private static String pickLocationText(TripPlan.Item item) {
        if (item.location() != null && !item.location().isBlank()) {
            return item.location().trim();
        }
        if (item.title() != null && !item.title().isBlank()) {
            return item.title().trim();
        }
        return null;
    }

    private static String buildGeocodeQuery(String city, String address) {
        return (!city.isEmpty() && !address.contains(city)) ? city + address : address;
    }

    private double[] tryGeocodeQuery(String query) {
        try {
            Map<String, Object> geo = amapService.geocode(query);
            Object lng = geo.get("lng");
            Object lat = geo.get("lat");
            if (lng instanceof Number nLng && lat instanceof Number nLat) {
                return new double[]{nLat.doubleValue(), nLng.doubleValue()};
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Haversine 球面距离（公里）。 */
    static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static String safe(String s) {
        return s == null ? "未命名" : s;
    }
}
