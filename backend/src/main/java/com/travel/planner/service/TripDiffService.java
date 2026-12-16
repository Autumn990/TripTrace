package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 行程条目级结构化 Diff：同时识别新增（added）、移除（removed）与修改（modified：时间/费用/地点/预算变化）。
 * 优先按条目稳定 id 匹配，缺失 id 时回退至「天数+标题」匹配。
 */
@Service
public class TripDiffService {

    public record Diff(String summary, List<String> added, List<String> removed, List<String> modified) {
        public Diff(String summary, List<String> added, List<String> removed) {
            this(summary, added, removed, List.of());
        }
    }

    private record Entry(String key, String label, int dayIndex, TripPlan.Item item) {
    }

    public Diff diff(TripPlan before, TripPlan after) {
        Map<String, Entry> bMap = indexEntries(before);
        Map<String, Entry> aMap = indexEntries(after);

        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> modified = new ArrayList<>();

        for (var e : aMap.entrySet()) {
            Entry old = bMap.get(e.getKey());
            if (old == null) {
                added.add(e.getValue().label());
            } else {
                String change = describeItemChange(old, e.getValue());
                if (change != null) {
                    modified.add(change);
                }
            }
        }
        for (var e : bMap.entrySet()) {
            if (!aMap.containsKey(e.getKey())) {
                removed.add(e.getValue().label());
            }
        }

        if (before != null && after != null) {
            if (!Objects.equals(before.budgetEstimate(), after.budgetEstimate())
                    && (before.budgetEstimate() != null || after.budgetEstimate() != null)) {
                modified.add("预估总预算：" + fmtMoney(before.budgetEstimate()) + " -> " + fmtMoney(after.budgetEstimate()));
            }
            if (!Objects.equals(before.days(), after.days()) && (before.days() != null || after.days() != null)) {
                modified.add("出行天数：" + before.days() + " 天 -> " + after.days() + " 天");
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("新增 ").append(added.size()).append(" 项，移除 ").append(removed.size())
                .append(" 项，调整 ").append(modified.size()).append(" 项。");
        if (!added.isEmpty()) {
            sb.append(" 新增：").append(String.join("、", added.subList(0, Math.min(5, added.size()))));
        }
        if (!removed.isEmpty()) {
            sb.append(" 移除：").append(String.join("、", removed.subList(0, Math.min(5, removed.size()))));
        }
        if (!modified.isEmpty()) {
            sb.append(" 调整：").append(String.join("；", modified.subList(0, Math.min(5, modified.size()))));
        }
        return new Diff(sb.toString(), added, removed, modified);
    }

    private Map<String, Entry> indexEntries(TripPlan plan) {
        Map<String, Entry> map = new LinkedHashMap<>();
        if (plan == null || plan.dayPlans() == null) {
            return map;
        }
        int seq = 0;
        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day == null || day.items() == null) {
                continue;
            }
            int dayIndex = day.dayIndex() == null ? ++seq : day.dayIndex();
            Map<String, Integer> dupCount = new LinkedHashMap<>();
            for (TripPlan.Item item : day.items()) {
                if (item == null || item.title() == null || item.title().isBlank()) {
                    continue;
                }
                String title = item.title().trim();
                String label = "D" + dayIndex + " " + title;
                String key;
                if (item.id() != null && !item.id().isBlank()) {
                    key = "id:" + item.id().trim();
                } else {
                    int occ = dupCount.merge(label, 1, Integer::sum);
                    key = occ == 1 ? "t:" + label : "t:" + label + "#" + occ;
                }
                map.put(key, new Entry(key, label, dayIndex, item));
            }
        }
        return map;
    }

    private String describeItemChange(Entry before, Entry after) {
        List<String> changes = new ArrayList<>();
        if (before.dayIndex() != after.dayIndex()) {
            changes.add("改至第 " + after.dayIndex() + " 天");
        }
        if (!eqText(before.item().title(), after.item().title())) {
            changes.add("名称改为「" + safe(after.item().title()) + "」");
        }
        if (!eqText(before.item().time(), after.item().time())) {
            changes.add("时间 " + safe(before.item().time()) + " -> " + safe(after.item().time()));
        }
        if (!Objects.equals(before.item().cost(), after.item().cost())) {
            changes.add("费用 " + fmtMoney(before.item().cost()) + " -> " + fmtMoney(after.item().cost()));
        }
        if (!eqText(before.item().location(), after.item().location())) {
            changes.add("地点改为「" + safe(after.item().location()) + "」");
        }
        if (changes.isEmpty()) {
            return null;
        }
        return after.label() + "（" + String.join("，", changes) + "）";
    }

    private static boolean eqText(String a, String b) {
        String na = a == null ? "" : a.trim();
        String nb = b == null ? "" : b.trim();
        return na.equals(nb);
    }

    private static String safe(String s) {
        return (s == null || s.isBlank()) ? "-" : s.trim();
    }

    private static String fmtMoney(Double v) {
        return v == null ? "-" : (v % 1 == 0 ? String.valueOf(v.longValue()) : String.valueOf(v)) + "元";
    }
}
