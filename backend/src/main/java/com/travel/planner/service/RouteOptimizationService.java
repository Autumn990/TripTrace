package com.travel.planner.service;

import com.travel.planner.dto.TripDetailVO;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripUpdateRequest;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一键地理顺路重排服务：基于高德坐标执行最近邻 + 2-opt 优化，减少同日绕路里程并生成新版本。 */
@Service
public class RouteOptimizationService {

    private final TripRepository tripRepository;
    private final TripService tripService;
    private final ValidationService validationService;
    private final CurrentUser currentUser;
    private final AuthService authService;

    public RouteOptimizationService(TripRepository tripRepository,
                                    TripService tripService,
                                    ValidationService validationService,
                                    CurrentUser currentUser,
                                    AuthService authService) {
        this.tripRepository = tripRepository;
        this.tripService = tripService;
        this.validationService = validationService;
        this.currentUser = currentUser;
        this.authService = authService;
    }

    public Map<String, Object> optimize(String tripId, Integer targetDayIndex) {
        long uid = requireUserId();
        TripPlan plan = tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> tripRepository.existsById(tripId)
                        ? new ForbiddenException("无权访问该行程")
                        : new ResourceNotFoundException("行程不存在"));

        TripPlan enriched = validationService != null ? validationService.enrichCoordinatesAndDuration(plan) : plan;
        double beforeKm = 0;
        double afterKm = 0;
        List<TripPlan.DayPlan> updatedDays = new ArrayList<>();
        boolean changed = false;

        if (enriched.dayPlans() != null) {
            for (int i = 0; i < enriched.dayPlans().size(); i++) {
                TripPlan.DayPlan day = enriched.dayPlans().get(i);
                if (day == null || day.items() == null || day.items().size() < 3) {
                    updatedDays.add(day);
                    continue;
                }
                int dayNo = day.dayIndex() != null ? day.dayIndex() : (i + 1);
                if (targetDayIndex != null && targetDayIndex > 0 && dayNo != targetDayIndex) {
                    updatedDays.add(day);
                    continue;
                }
                DayOptResult res = optimizeDayItems(day.items());
                beforeKm += res.beforeKm();
                afterKm += res.afterKm();
                if (res.reordered()) {
                    changed = true;
                }
                updatedDays.add(new TripPlan.DayPlan(day.dayIndex(), day.theme(), res.items()));
            }
        }

        double roundedBefore = Math.round(beforeKm * 100.0) / 100.0;
        double roundedAfter = Math.round(afterKm * 100.0) / 100.0;
        double savedKm = Math.max(0.0, Math.round((beforeKm - afterKm) * 100.0) / 100.0);

        TripDetailVO detail;
        if (changed) {
            TripPlan next = new TripPlan(
                    enriched.title(), enriched.destination(), enriched.days(), enriched.travelers(),
                    enriched.budgetEstimate(), enriched.summary(), updatedDays, enriched.budgetBreakdown(),
                    enriched.tips(), enriched.degraded(), enriched.warnings(), enriched.startDate(),
                    enriched.budgetLimit(), enriched.budgetPerPerson(), enriched.pace(), enriched.interests()
            );
            String note = savedKm > 0
                    ? String.format("一键顺路重排（节省约 %.1f 公里）", savedKm)
                    : "一键顺路重排";
            int expectedVersion = tripRepository.maxVersion(tripId);
            if (expectedVersion <= 0) {
                throw new IllegalArgumentException("行程版本异常，请刷新后重试");
            }
            detail = tripService.updateOwned(tripId, new TripUpdateRequest(next, note, true, expectedVersion));
        } else {
            detail = tripService.getDetail(tripId);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("changed", changed);
        out.put("beforeKm", roundedBefore);
        out.put("afterKm", roundedAfter);
        out.put("savedKm", savedKm);
        out.put("detail", detail);
        return out;
    }

    public record DayOptResult(List<TripPlan.Item> items, double beforeKm, double afterKm, boolean reordered) {}

    /** 纯算法：对单日具备有效经纬度的节点做最近邻 + 2-opt 顺路优化（无坐标节点保持原位）。 */
    public static DayOptResult optimizeDayItems(List<TripPlan.Item> original) {
        if (original == null || original.size() < 3) {
            return new DayOptResult(original == null ? List.of() : original, 0, 0, false);
        }
        List<Integer> coordIndices = new ArrayList<>();
        List<TripPlan.Item> coordItems = new ArrayList<>();
        for (int i = 0; i < original.size(); i++) {
            TripPlan.Item it = original.get(i);
            if (it != null && it.lat() != null && it.lng() != null) {
                coordIndices.add(i);
                coordItems.add(it);
            }
        }
        int m = coordItems.size();
        if (m < 3) {
            return new DayOptResult(original, 0, 0, false);
        }

        double beforeKm = totalDistance(coordItems);
        // 固定起点，以最近邻构建初始路径，再用 2-opt 消除交叉边
        int[] route = new int[m];
        boolean[] used = new boolean[m];
        route[0] = 0;
        used[0] = true;
        for (int step = 1; step < m; step++) {
            int prev = route[step - 1];
            int best = -1;
            double bestDist = Double.MAX_VALUE;
            for (int c = 0; c < m; c++) {
                if (used[c]) continue;
                double d = dist(coordItems.get(prev), coordItems.get(c));
                if (d < bestDist) {
                    bestDist = d;
                    best = c;
                }
            }
            route[step] = best;
            used[best] = true;
        }

        boolean improved = true;
        int guard = 0;
        while (improved && guard++ < 64) {
            improved = false;
            for (int i = 1; i < m - 1; i++) {
                for (int k = i + 1; k < m; k++) {
                    double cur = dist(coordItems.get(route[i - 1]), coordItems.get(route[i]))
                            + (k + 1 < m ? dist(coordItems.get(route[k]), coordItems.get(route[k + 1])) : 0);
                    double alt = dist(coordItems.get(route[i - 1]), coordItems.get(route[k]))
                            + (k + 1 < m ? dist(coordItems.get(route[i]), coordItems.get(route[k + 1])) : 0);
                    if (alt + 1e-6 < cur) {
                        reverse(route, i, k);
                        improved = true;
                    }
                }
            }
        }

        List<TripPlan.Item> optCoord = new ArrayList<>(m);
        boolean orderChanged = false;
        for (int i = 0; i < m; i++) {
            if (route[i] != i) orderChanged = true;
            optCoord.add(coordItems.get(route[i]));
        }
        double afterKm = totalDistance(optCoord);
        if (!orderChanged || afterKm >= beforeKm - 0.05) {
            return new DayOptResult(original, beforeKm, beforeKm, false);
        }

        List<TripPlan.Item> merged = new ArrayList<>(original);
        for (int i = 0; i < m; i++) {
            int slotIdx = coordIndices.get(i);
            TripPlan.Item slotOriginal = original.get(slotIdx);
            TripPlan.Item moved = optCoord.get(i);
            // 保留原时间槽位，避免重排后出现时间倒序/重叠
            String keptTime = slotOriginal.time() != null && !slotOriginal.time().isBlank()
                    ? slotOriginal.time()
                    : moved.time();
            merged.set(slotIdx, new TripPlan.Item(
                    keptTime, moved.type(), moved.title(), moved.description(), moved.location(),
                    moved.cost(), moved.tip(), moved.sourceType(), moved.sourceName(),
                    moved.id(), moved.lng(), moved.lat(), moved.durationMinutes()
            ));
        }
        return new DayOptResult(merged, beforeKm, afterKm, true);
    }

    private static double totalDistance(List<TripPlan.Item> items) {
        double sum = 0;
        for (int i = 1; i < items.size(); i++) {
            sum += dist(items.get(i - 1), items.get(i));
        }
        return sum;
    }

    private static double dist(TripPlan.Item a, TripPlan.Item b) {
        return ValidationService.haversineKm(a.lat(), a.lng(), b.lat(), b.lng());
    }

    private static void reverse(int[] arr, int l, int r) {
        while (l < r) {
            int tmp = arr[l];
            arr[l] = arr[r];
            arr[r] = tmp;
            l++;
            r--;
        }
    }

    private long requireUserId() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(u);
    }
}
