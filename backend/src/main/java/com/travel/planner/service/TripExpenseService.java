package com.travel.planner.service;

import com.travel.planner.dto.TripExpenseLedgerVO;
import com.travel.planner.dto.TripExpenseLedgerVO.CategoryStat;
import com.travel.planner.dto.TripExpenseLedgerVO.ExpenseItemVO;
import com.travel.planner.dto.TripExpenseRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TripExpenseRepository;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 行程预算明细与每日消费记账服务（自动初始化老行程明细，增删改实时聚合 KPI 与分类占比）。 */
@Service
public class TripExpenseService {

    private static final List<String> STANDARD_CATEGORIES = List.of(
            "住宿费用", "交通出行", "餐饮美食", "景点门票", "其他开销"
    );

    private final TripExpenseRepository expenseRepository;
    private final TripRepository tripRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;

    public TripExpenseService(TripExpenseRepository expenseRepository,
                              TripRepository tripRepository,
                              CurrentUser currentUser,
                              AuthService authService) {
        this.expenseRepository = expenseRepository;
        this.tripRepository = tripRepository;
        this.currentUser = currentUser;
        this.authService = authService;
    }

    @Transactional
    public TripExpenseLedgerVO getLedger(String tripId) {
        long uid = requireUserId();
        TripPlan plan = loadOwnedPlan(tripId, uid);
        if (expenseRepository.claimInitialization(tripId)) {
            seedInitialExpensesIfNeeded(tripId, uid, plan);
        }
        return buildLedger(tripId, uid, plan);
    }

    @Transactional
    public TripExpenseLedgerVO addExpense(String tripId, TripExpenseRequest req) {
        long uid = requireUserId();
        TripPlan plan = loadOwnedPlan(tripId, uid);
        if (expenseRepository.claimInitialization(tripId)) {
            seedInitialExpensesIfNeeded(tripId, uid, plan);
        }
        int dayIdx = req.dayIndex() == null ? 1 : Math.max(1, req.dayIndex());
        String date = normalizeDate(req.expenseDate(), plan.startDate(), dayIdx);
        expenseRepository.insert(tripId, uid, dayIdx, date,
                normalizeCategory(req.category()), req.title(), money(req.amount()), req.note(),
                req.payerName(), req.splitMembers());
        return buildLedger(tripId, uid, plan);
    }

    @Transactional
    public TripExpenseLedgerVO updateExpense(String tripId, String expenseId, TripExpenseRequest req) {
        long uid = requireUserId();
        TripPlan plan = loadOwnedPlan(tripId, uid);
        expenseRepository.findOwned(tripId, expenseId, uid)
                .orElseThrow(() -> new ResourceNotFoundException("消费记录不存在"));
        int dayIdx = req.dayIndex() == null ? 1 : Math.max(1, req.dayIndex());
        String date = normalizeDate(req.expenseDate(), plan.startDate(), dayIdx);
        expenseRepository.updateOwned(tripId, expenseId, uid, dayIdx, date,
                normalizeCategory(req.category()), req.title(), money(req.amount()), req.note(),
                req.payerName(), req.splitMembers());
        return buildLedger(tripId, uid, plan);
    }

    @Transactional
    public TripExpenseLedgerVO deleteExpense(String tripId, String expenseId) {
        long uid = requireUserId();
        TripPlan plan = loadOwnedPlan(tripId, uid);
        if (!expenseRepository.deleteOwned(tripId, expenseId, uid)) {
            throw new ResourceNotFoundException("消费记录不存在");
        }
        return buildLedger(tripId, uid, plan);
    }

    private void seedInitialExpensesIfNeeded(String tripId, long uid, TripPlan plan) {
        List<TripExpenseRepository.ExpenseRow> existing = expenseRepository.listByTrip(tripId, uid);
        if (!existing.isEmpty() || plan == null) {
            return;
        }
        boolean seededFromItems = false;
        double accSum = 0, transSum = 0;
        if (plan.dayPlans() != null) {
            for (int i = 0; i < plan.dayPlans().size(); i++) {
                TripPlan.DayPlan day = plan.dayPlans().get(i);
                int dayIdx = day.dayIndex() != null ? day.dayIndex() : (i + 1);
                String dateStr = normalizeDate("", plan.startDate(), dayIdx);
                if (day.items() == null) continue;
                for (TripPlan.Item item : day.items()) {
                    if (item == null || item.cost() == null || item.cost() <= 0) continue;
                    String cat = mapItemTypeToCategory(item.type());
                    if ("住宿费用".equals(cat)) accSum += item.cost();
                    if ("交通出行".equals(cat)) transSum += item.cost();
                    expenseRepository.insert(tripId, uid, dayIdx, dateStr, cat, item.title(), item.cost(),
                            item.tip() != null ? item.tip() : "");
                    seededFromItems = true;
                }
            }
        }
        TripPlan.BudgetBreakdown bb = plan.budgetBreakdown();
        if (bb != null) {
            String day1Date = normalizeDate("", plan.startDate(), 1);
            if (bb.accommodation() != null && bb.accommodation() > accSum) {
                double diff = Math.round(bb.accommodation() - accSum);
                if (diff > 0) {
                    expenseRepository.insert(tripId, uid, 1, day1Date, "住宿费用",
                            (plan.destination() == null ? "" : plan.destination()) + "酒店住宿安排", diff, "行程住宿预算预留");
                    seededFromItems = true;
                }
            }
            if (bb.transport() != null && bb.transport() > transSum) {
                double diff = Math.round(bb.transport() - transSum);
                if (diff > 0) {
                    expenseRepository.insert(tripId, uid, 1, day1Date, "交通出行",
                            "往返大交通及当地出行", diff, "高铁/打车及接驳预估");
                    seededFromItems = true;
                }
            }
            if (!seededFromItems) {
                if (bb.food() != null && bb.food() > 0) {
                    expenseRepository.insert(tripId, uid, 1, day1Date, "餐饮美食", "当地特色餐饮美食", bb.food(), "");
                }
                if (bb.tickets() != null && bb.tickets() > 0) {
                    expenseRepository.insert(tripId, uid, 1, day1Date, "景点门票", "景区门票与体验项目", bb.tickets(), "");
                }
                if (bb.other() != null && bb.other() > 0) {
                    expenseRepository.insert(tripId, uid, 1, day1Date, "其他开销", "备用品与伴手礼", bb.other(), "");
                }
            }
        }
    }

    private TripExpenseLedgerVO buildLedger(String tripId, long uid, TripPlan plan) {
        List<TripExpenseRepository.ExpenseRow> rows = expenseRepository.listByTrip(tripId, uid);
        BigDecimal total = sumAmounts(rows);
        double totalValue = total.doubleValue();

        int travelersCount = parseTravelersCount(plan.travelers());
        double planned = resolvePlannedBudget(plan, totalValue, travelersCount);
        double perPerson = travelersCount > 0 ? Math.round((totalValue / travelersCount) * 100.0) / 100.0 : totalValue;
        double remaining = Math.round((planned - totalValue) * 100.0) / 100.0;
        double usagePct = planned > 0 ? Math.round((totalValue / planned) * 1000.0) / 10.0 : 0.0;

        Map<String, BigDecimal> catTotals = new LinkedHashMap<>();
        for (String cat : STANDARD_CATEGORIES) catTotals.put(cat, BigDecimal.ZERO);
        for (TripExpenseRepository.ExpenseRow row : rows) {
            String cat = normalizeCategory(row.category());
            catTotals.merge(cat, row.amount(), BigDecimal::add);
        }

        final double denom = totalValue;
        List<CategoryStat> stats = catTotals.entrySet().stream()
                .filter(e -> e.getValue().signum() > 0 || !"其他开销".equals(e.getKey()))
                .map(e -> {
                    BigDecimal amt = e.getValue().setScale(2, RoundingMode.HALF_UP);
                    double pct = denom > 0 ? Math.round((amt.doubleValue() / denom) * 1000.0) / 10.0 : 0.0;
                    return new CategoryStat(e.getKey(), amt, pct);
                })
                .toList();

        double corePct = denom > 0
                ? Math.round(((catTotals.getOrDefault("住宿费用", BigDecimal.ZERO).add(catTotals.getOrDefault("交通出行", BigDecimal.ZERO)).doubleValue()) / denom) * 1000.0) / 10.0
                : 0.0;
        String advice;
        if (total.signum() == 0) {
            advice = "暂无消费记录，点击右上角「+ 记一笔」即可随时记账并实时统计预算使用情况。";
        } else if (remaining < 0) {
            advice = "当前累计开支已超出计划预算 ¥" + Math.round(Math.abs(remaining)) + "，建议核对住宿与弹性消费项。";
        } else if (corePct > 0) {
            advice = "住宿与交通占总开支的 " + Math.round(corePct) + "%，整体结构合理，仍在预算安全区间。";
        } else {
            advice = "当前预算使用率 " + usagePct + "%，结余 ¥" + Math.round(remaining) + " 可用于伴手礼或特色体验。";
        }

        List<ExpenseItemVO> items = rows.stream()
                .map(r -> new ExpenseItemVO(
                        r.id(), r.tripId(), r.dayIndex(), r.expenseDate(),
                        normalizeCategory(r.category()), r.title(), r.amount(), r.note(),
                        r.createdAt(), r.updatedAt(), r.payerName(), r.splitMembers()))
                .toList();

        List<TripExpenseLedgerVO.SettlementVO> settlements = computeSettlements(rows);

        return new TripExpenseLedgerVO(tripId, planned, total, usagePct, perPerson, remaining,
                travelersCount, advice, stats, items, settlements);
    }

    /** 精确到分的 AA 最小转账结算算法：基于付款人与参与分摊人计算净应收/应付并贪心配平。 */
    public static List<TripExpenseLedgerVO.SettlementVO> computeSettlements(List<TripExpenseRepository.ExpenseRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Map<String, BigDecimal> balances = new LinkedHashMap<>();
        boolean hasSplit = false;
        for (TripExpenseRepository.ExpenseRow r : rows) {
            if (r == null || r.amount() == null || r.amount().signum() <= 0) continue;
            String payer = r.payerName() == null ? "" : r.payerName().trim();
            String splitRaw = r.splitMembers() == null ? "" : r.splitMembers().trim();
            if (payer.isEmpty() || splitRaw.isEmpty()) continue;
            List<String> participants = java.util.Arrays.stream(splitRaw.split("[,，、;；\\s]+"))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .distinct()
                    .toList();
            if (participants.isEmpty()) continue;
            if (participants.size() == 1 && participants.get(0).equals(payer)) continue;
            hasSplit = true;

            BigDecimal amount = r.amount().setScale(2, RoundingMode.HALF_UP);
            balances.merge(payer, amount, BigDecimal::add);

            long cents = amount.movePointRight(2).longValueExact();
            long n = participants.size();
            long base = cents / n;
            long rem = cents % n;
            for (int i = 0; i < participants.size(); i++) {
                long shareCents = base + (i < rem ? 1 : 0);
                BigDecimal share = BigDecimal.valueOf(shareCents).movePointLeft(2);
                balances.merge(participants.get(i), share.negate(), BigDecimal::add);
            }
        }
        if (!hasSplit) {
            return List.of();
        }

        List<Map.Entry<String, BigDecimal>> debtors = new java.util.ArrayList<>();
        List<Map.Entry<String, BigDecimal>> creditors = new java.util.ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : balances.entrySet()) {
            int cmp = e.getValue().compareTo(BigDecimal.ZERO);
            if (cmp < 0) debtors.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), e.getValue().negate()));
            else if (cmp > 0) creditors.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), e.getValue()));
        }
        debtors.sort((a, b) -> b.getValue().compareTo(a.getValue()));
        creditors.sort((a, b) -> b.getValue().compareTo(a.getValue()));

        List<TripExpenseLedgerVO.SettlementVO> out = new java.util.ArrayList<>();
        int i = 0, j = 0;
        while (i < debtors.size() && j < creditors.size()) {
            var d = debtors.get(i);
            var c = creditors.get(j);
            BigDecimal pay = d.getValue().min(c.getValue()).setScale(2, RoundingMode.HALF_UP);
            if (pay.signum() > 0) {
                out.add(new TripExpenseLedgerVO.SettlementVO(d.getKey(), c.getKey(), pay));
            }
            d.setValue(d.getValue().subtract(pay));
            c.setValue(c.getValue().subtract(pay));
            if (d.getValue().signum() <= 0) i++;
            if (c.getValue().signum() <= 0) j++;
        }
        return out;
    }

    static BigDecimal sumAmounts(List<TripExpenseRepository.ExpenseRow> rows) {
        return rows.stream().map(TripExpenseRepository.ExpenseRow::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("消费金额不能为负数");
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    private TripPlan loadOwnedPlan(String tripId, long uid) {
        return tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> tripRepository.existsById(tripId)
                        ? new ForbiddenException("无权访问该行程")
                        : new ResourceNotFoundException("行程不存在"));
    }

    private long requireUserId() {
        String username = currentUser.username()
                .orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(username);
    }

    private static double resolvePlannedBudget(TripPlan plan, double currentTotal, int travelersCount) {
        if (plan.budgetLimit() != null && plan.budgetLimit() > 0) {
            boolean perPerson = plan.budgetPerPerson() == null || plan.budgetPerPerson();
            double base = perPerson ? plan.budgetLimit() * travelersCount : plan.budgetLimit();
            return Math.round(base);
        }
        if (plan.budgetEstimate() != null && plan.budgetEstimate() > 0) {
            // budgetEstimate 按全队总预算语义定义，不得再次乘以人数
            return Math.round(plan.budgetEstimate());
        }
        return currentTotal > 0 ? Math.round(currentTotal * 1.15) : 3000.0;
    }

    private static int parseTravelersCount(String travelers) {
        return ValidationService.parseHeadcount(travelers);
    }

    private static String normalizeDate(String rawDate, String startDate, int dayIndex) {
        if (rawDate != null && !rawDate.isBlank()) {
            return rawDate.trim();
        }
        if (startDate != null && !startDate.isBlank()) {
            try {
                return LocalDate.parse(startDate.trim()).plusDays(Math.max(0, dayIndex - 1)).toString();
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private static String normalizeCategory(String raw) {
        if (raw == null || raw.isBlank()) return "其他开销";
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (t.contains("住") || t.contains("宿") || t.contains("酒店")) return "住宿费用";
        if (t.contains("交") || t.contains("车") || t.contains("机") || t.contains("铁")) return "交通出行";
        if (t.contains("餐") || t.contains("吃") || t.contains("食")) return "餐饮美食";
        if (t.contains("票") || t.contains("景") || t.contains("玩")) return "景点门票";
        return STANDARD_CATEGORIES.contains(raw.trim()) ? raw.trim() : "其他开销";
    }

    private static String mapItemTypeToCategory(String type) {
        if (type == null) return "其他开销";
        String t = type.trim().toLowerCase(Locale.ROOT);
        if (t.contains("住") || t.contains("stay") || t.contains("hotel")) return "住宿费用";
        if (t.contains("交") || t.contains("transport")) return "交通出行";
        if (t.contains("餐") || t.contains("food")) return "餐饮美食";
        if (t.contains("景") || t.contains("sight") || t.contains("ticket")) return "景点门票";
        return "其他开销";
    }
}
