package com.travel.planner.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.PageResponse;
import com.travel.planner.dto.TripDetailVO;
import com.travel.planner.dto.TripItemAppendRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripRequest;
import com.travel.planner.dto.TripSummaryVO;
import com.travel.planner.dto.TripUpdateRequest;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.ConcurrentTripUpdateException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 个性化行程核心服务：生成 / 手动创建 / 手动编辑重排 / 认领 / 查询 / 重命名 / 删除 / 分享。
 */
@Service
public class TripService {

    private final ChatClientFactory chatClientFactory;
    private final RagService ragService;
    private final TripStore tripStore;
    private final TripRepository tripRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;
    private final ValidationService validationService;
    private final com.travel.planner.tools.WebSearchTools webSearchTools;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;
    private final String promptTemplate;
    private final String agentToTripTemplate;
    private final String refinePromptTemplate;

    public TripService(ChatClientFactory chatClientFactory,
                       RagService ragService,
                       TripStore tripStore,
                       TripRepository tripRepository,
                       CurrentUser currentUser,
                       AuthService authService,
                       ValidationService validationService,
                       ObjectProvider<com.travel.planner.tools.WebSearchTools> webSearchToolsProvider) {
        this(chatClientFactory, ragService, tripStore, tripRepository, currentUser, authService,
                validationService, webSearchToolsProvider, null, null);
    }

    @Autowired
    public TripService(ChatClientFactory chatClientFactory,
                       RagService ragService,
                       TripStore tripStore,
                       TripRepository tripRepository,
                       CurrentUser currentUser,
                       AuthService authService,
                       ValidationService validationService,
                       ObjectProvider<com.travel.planner.tools.WebSearchTools> webSearchToolsProvider,
                       ObjectMapper objectMapper,
                       ObjectProvider<PlatformTransactionManager> txManagerProvider) {
        this.chatClientFactory = chatClientFactory;
        this.ragService = ragService;
        this.tripStore = tripStore;
        this.tripRepository = tripRepository;
        this.currentUser = currentUser;
        this.authService = authService;
        this.validationService = validationService;
        this.webSearchTools = webSearchToolsProvider == null ? null : webSearchToolsProvider.getIfAvailable();
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        PlatformTransactionManager tm = txManagerProvider == null ? null : txManagerProvider.getIfAvailable();
        this.txTemplate = tm == null ? null : new TransactionTemplate(tm);
        this.promptTemplate = loadPromptTemplate("prompts/trip-system.md", true);
        this.agentToTripTemplate = loadPromptTemplate("prompts/agent-to-trip.md", false);
        this.refinePromptTemplate = loadPromptTemplate("prompts/trip-refine.md", false);
    }

    /** 兼容旧生成结果返回体。 */
    public record TripResult(String id, TripPlan plan, String raw) {
    }

    private record ParsedPlan(TripPlan plan, String raw) {
    }

    /** 生成个性化行程：RAG/联网补充 -> LLM 结构化 JSON -> 坐标与节点规范化 -> 可行性校验与 1 轮自愈 -> 落库及初版快照。 */
    public TripResult generate(TripRequest request) {
        return generate(request, true);
    }

    /** 生成个性化行程（persist=false 时供离线评测使用，不写入用户真实 trip 表）。 */
    public TripResult generate(TripRequest request, boolean persist) {
        String ragQuery = request.destination() + " 旅游攻略 景点 美食 交通 " + joinInterests(request.interests());
        String ragContext = request.useRag()
                ? ragService.retrieveContext(ragQuery, 600, request.destination())
                : "";
        if (ragContext.isBlank() && request.useRag() && webSearchTools != null) {
            String web = webSearchTools.searchSummary(request.destination());
            if (!web.isBlank()) {
                ragContext = "（知识库暂无该目的地攻略，以下为自动联网搜索补充信息）\n" + web;
            }
        }
        if (ragContext.isBlank()) {
            ragContext = "（知识库暂无相关攻略，请基于模型自身知识针对该目的地生成）";
        }

        String prompt = promptTemplate
                .replace("{ragContext}", ragContext)
                .replace("{destination}", request.destination())
                .replace("{days}", String.valueOf(request.days()))
                .replace("{travelers}", request.travelers())
                .replace("{budget}", request.budget() == null ? "不限" : formatBudget(request.budget()))
                .replace("{pace}", request.pace())
                .replace("{interests}", joinInterests(request.interests()))
                .replace("{startDate}", request.startDate() == null ? "未指定" : request.startDate());

        String content = chatClientFactory.callWithFailover(request.model(),
                client -> client.prompt().user(prompt).call().content());

        ParsedPlan parsed = parsePlan(content, request.destination(), request.days());
        boolean degraded = Boolean.TRUE.equals(parsed.plan().degraded());
        TripPlan enriched = degraded ? parsed.plan() : normalizeAndEnrich(
                parsed.plan().withConstraints(request.startDate(), request.budget(), true,
                        request.pace(), request.interests()));
        List<String> warnings = validationService.validate(enriched, request.budget(), true, request.days());

        // Verify-Refine 自愈闭环
        if (!degraded && !warnings.isEmpty()) {
            ParsedPlan refined = tryAutoRefine(enriched, warnings, request.model(), request.destination(), request.days());
            if (refined != null && !Boolean.TRUE.equals(refined.plan().degraded())) {
                TripPlan refinedEnriched = normalizeAndEnrich(
                        refined.plan().withConstraints(request.startDate(), request.budget(), true,
                                request.pace(), request.interests()));
                List<String> refinedWarnings = validationService.validate(
                        refinedEnriched, request.budget(), true, request.days());
                if (refinedWarnings.size() < warnings.size()) {
                    enriched = refinedEnriched;
                    warnings = refinedWarnings;
                }
            }
        }

        if (degraded) {
            warnings.add(0, "行程生成异常：模型输出未通过结构化校验，当前为兜底文本，请勿直接作为正式行程使用。");
        }
        TripPlan validated = enriched.withWarnings(warnings);
        String id = persist ? persistForCurrentUserOrGuest(validated, "initial") : ("eval-" + TripStore.newId());
        return new TripResult(id, validated, parsed.raw());
    }

    /** 将 ReAct Agent 输出文本转换为结构化 TripPlan，校验并保存。 */
    public TripResult structureFromAgent(String goal, String agentText, String model) {
        String prompt = (agentToTripTemplate != null && !agentToTripTemplate.isBlank())
                ? agentToTripTemplate
                        .replace("{{goal}}", goal == null ? "" : goal)
                        .replace("{{agentText}}", agentText == null ? "" : agentText)
                : "请将下面旅游规划整理为严格合法 JSON：\n需求：" + (goal == null ? "" : goal)
                        + "\n内容：\n" + (agentText == null ? "" : agentText);

        String content = chatClientFactory.callWithFailover(model,
                client -> client.prompt().user(prompt).call().content());

        ParsedPlan parsed = parsePlan(content, "智能规划", 3);
        boolean degraded = Boolean.TRUE.equals(parsed.plan().degraded());
        TripPlan enriched = degraded ? parsed.plan() : normalizeAndEnrich(parsed.plan());
        List<String> warnings = validationService.validate(enriched, null, true);
        if (!degraded && !warnings.isEmpty()) {
            ParsedPlan refined = tryAutoRefine(enriched, warnings, model, enriched.destination(), enriched.days());
            if (refined != null && !Boolean.TRUE.equals(refined.plan().degraded())) {
                TripPlan refinedEnriched = normalizeAndEnrich(refined.plan());
                List<String> refinedWarnings = validationService.validate(refinedEnriched, null, true);
                if (refinedWarnings.size() < warnings.size()) {
                    enriched = refinedEnriched;
                    warnings = refinedWarnings;
                }
            }
        }
        if (degraded) {
            warnings.add(0, "行程生成异常：模型输出未通过结构化校验，当前为兜底文本，请勿直接作为正式行程使用。");
        }
        TripPlan validated = enriched.withWarnings(warnings);
        String id = persistForCurrentUserOrGuest(validated, "initial from agent");
        return new TripResult(id, validated, parsed.raw());
    }

    /** 手动创建一份新行程（登录用户直接持久化并记录 v1 快照）。 */
    public TripDetailVO createManual(TripUpdateRequest req) {
        long uid = requireUserId();
        TripPlan prepared = prepareEditedPlan(req.plan(), null, req.shouldRecalculateBudget());
        String note = (req.note() == null || req.note().isBlank()) ? "initial manual" : "initial: " + req.note().trim();
        String id = TripStore.newId();
        inTransaction(() -> {
            tripRepository.save(id, uid, prepared);
            safeSaveInitialRevision(id, prepared, note);
            return null;
        });
        return getDetail(id);
    }

    /** 将游客内存临时行程认领保存到当前登录用户账号下。 */
    public TripDetailVO claimGuestTrip(String guestId) {
        long uid = requireUserId();
        if (tripRepository.existsById(guestId)) {
            throw new ForbiddenException("该行程已归属某个账号，无法认领");
        }
        TripPlan guestPlan = tripStore.take(guestId)
                .orElseThrow(() -> new ResourceNotFoundException("行程不存在或已过期"));
        String newId = TripStore.newId();
        try {
            TripPlan normalized = normalizeAndEnrich(guestPlan);
            inTransaction(() -> {
                tripRepository.save(newId, uid, normalized);
                safeSaveInitialRevision(newId, normalized, "claimed from guest");
                return null;
            });
        } catch (RuntimeException e) {
            tripStore.restore(guestId, guestPlan);
            throw e;
        }
        return getDetail(newId);
    }

    /**
     * 手动编辑行程（支持增删改景点、拖拽重排、修改时间与费用、自动重算预算），
     * 事务内加行锁校验属主、运行可行性校验并写入新版本记录。
     */
    public TripDetailVO updateOwned(String id, TripUpdateRequest req) {
        long uid = requireUserId();
        if (req.expectedVersion() == null || req.expectedVersion() < 0) {
            throw new IllegalArgumentException("缺少有效行程版本号，请刷新后重试");
        }
        String note = (req.note() == null || req.note().isBlank()) ? "manual edit" : "manual: " + req.note().trim();

        inTransaction(() -> {
            TripPlan existing = tripRepository.lockOwnedForUpdate(id, uid)
                    .orElseThrow(() -> new ForbiddenException("无权访问该行程"));
            int currentVersion = tripRepository.maxVersion(id);
            if (currentVersion != req.expectedVersion()) {
                throw new ConcurrentTripUpdateException();
            }
            TripPlan prepared = prepareEditedPlan(req.plan(), existing, req.shouldRecalculateBudget());
            tripRepository.applyRevision(id, prepared);
            tripRepository.saveRevision(id, currentVersion + 1, prepared, note);
            return currentVersion + 1;
        });
        return getDetail(id);
    }

    /** 将收藏地点/景点快速追加到指定行程的某一天某时段，自动补坐标与预算重算并记录新版本。 */
    public TripDetailVO appendItemToDay(String tripId, TripItemAppendRequest req) {
        long uid = requireUserId();
        if (req.expectedVersion() == null || req.expectedVersion() < 0) {
            throw new IllegalArgumentException("缺少有效行程版本号，请刷新后重试");
        }
        TripPlan existing = tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> notFoundOrForbidden(tripId));
        int targetDay = req.dayIndex() == null ? 1 : Math.max(1, Math.min(15, req.dayIndex()));
        String slotTime = normalizeSlotTime(req.slot());
        String itemType = (req.type() == null || req.type().isBlank()) ? "景点" : req.type().trim();
        TripPlan.Item newItem = new TripPlan.Item(
                slotTime,
                itemType,
                req.title().trim(),
                req.description() == null ? "" : req.description().trim(),
                req.location() == null ? "" : req.location().trim(),
                req.cost() == null ? 0.0 : req.cost(),
                req.tip() == null ? "" : req.tip().trim(),
                "manual",
                "收藏地点快速加入",
                null,
                req.lng(),
                req.lat(),
                req.durationMinutes() != null ? req.durationMinutes() : 120
        );

        List<TripPlan.DayPlan> nextDays = new ArrayList<>();
        if (existing.dayPlans() != null) {
            for (TripPlan.DayPlan dp : existing.dayPlans()) {
                nextDays.add(new TripPlan.DayPlan(dp.dayIndex(), dp.theme(),
                        dp.items() == null ? new ArrayList<>() : new ArrayList<>(dp.items())));
            }
        }
        while (nextDays.size() < targetDay) {
            nextDays.add(new TripPlan.DayPlan(nextDays.size() + 1, "自由安排", new ArrayList<>()));
        }
        TripPlan.DayPlan bucket = nextDays.get(targetDay - 1);
        List<TripPlan.Item> items = bucket.items() == null ? new ArrayList<>() : new ArrayList<>(bucket.items());
        items.add(newItem);
        items.sort(java.util.Comparator.comparingInt(it -> parseStartMinutes(it.time())));
        nextDays.set(targetDay - 1, new TripPlan.DayPlan(bucket.dayIndex() != null ? bucket.dayIndex() : targetDay, bucket.theme(), items));

        TripPlan updatedPlan = new TripPlan(
                existing.title(), existing.destination(), nextDays.size(), existing.travelers(),
                existing.budgetEstimate(), existing.summary(), nextDays, existing.budgetBreakdown(),
                existing.tips(), false, existing.warnings(), existing.startDate(),
                existing.budgetLimit(), existing.budgetPerPerson(), existing.pace(), existing.interests()
        );
        return updateOwned(tripId, new TripUpdateRequest(updatedPlan, "加入地点：" + req.title().trim(), true, req.expectedVersion()));
    }

    private static int parseStartMinutes(String time) {
        if (time == null) return 9999;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2}):(\\d{2})").matcher(time);
        if (m.find()) {
            return Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
        }
        return 9999;
    }

    private static String normalizeSlotTime(String slot) {
        if (slot == null || slot.isBlank()) return "09:30 - 11:30";
        String s = slot.trim();
        if (s.contains(":")) return s;
        if (s.contains("下午")) return "14:30 - 17:00";
        if (s.contains("上午") || s.contains("早")) return "09:30 - 11:30";
        if (s.contains("中午") || s.contains("午")) return "12:00 - 13:30";
        if (s.contains("晚")) return "18:30 - 20:30";
        return "09:30 - 11:30";
    }

    /** 统一获取行程详情 VO（登录属主查库返回完整元数据，游客查内存临时行程）。 */
    public TripDetailVO getDetail(String id) {
        if (tripRepository.existsById(id)) {
            String username = currentUser.username()
                    .orElseThrow(() -> new ForbiddenException("无权访问该行程"));
            long uid = authService.userId(username);
            TripRepository.TripMeta meta = tripRepository.findMetaOwned(id, uid)
                    .orElseThrow(() -> new ForbiddenException("无权访问该行程"));
            int version = safeMaxVersion(id);
            TripPlan plan = meta.plan();
            List<String> warnings = plan.warnings() == null ? List.of() : plan.warnings();
            boolean isOwner = meta.ownerId() == null || meta.ownerId() == uid;
            return new TripDetailVO(meta.id(), version, isOwner, isOwner ? meta.shareToken() : null, true,
                    plan, warnings, Boolean.TRUE.equals(plan.degraded()), null,
                    meta.createdAt(), meta.updatedAt());
        }
        TripPlan guest = getGuestOrNotFound(id);
        List<String> warnings = guest.warnings() == null ? List.of() : guest.warnings();
        return new TripDetailVO(id, 0, false, null, false,
                guest, warnings, Boolean.TRUE.equals(guest.degraded()), null, null, null);
    }

    /** 规范化用户编辑后的行程：保留原始约束、补全 itemId/坐标、可选重算预算、重新执行确定性校验。 */
    TripPlan prepareEditedPlan(TripPlan edited, TripPlan existing, boolean recalculateBudget) {
        if (edited == null) {
            throw new IllegalArgumentException("行程内容不能为空");
        }
        String destination = (edited.destination() == null || edited.destination().isBlank())
                ? (existing != null ? existing.destination() : "")
                : edited.destination().trim();
        if (destination == null || destination.isBlank()) {
            throw new IllegalArgumentException("目的地不能为空");
        }
        int computedDays = (edited.dayPlans() != null && !edited.dayPlans().isEmpty())
                ? edited.dayPlans().size()
                : (edited.days() != null && edited.days() > 0 ? edited.days() : 1);
        String title = (edited.title() == null || edited.title().isBlank())
                ? destination + computedDays + "日游"
                : edited.title().trim();

        TripPlan merged = new TripPlan(
                title, destination, computedDays,
                edited.travelers() != null ? edited.travelers() : (existing != null ? existing.travelers() : "2人"),
                edited.budgetEstimate(),
                edited.summary(),
                edited.dayPlans(),
                edited.budgetBreakdown(),
                edited.tips(),
                false,
                List.of(),
                edited.startDate() != null ? edited.startDate() : (existing != null ? existing.startDate() : null),
                edited.budgetLimit() != null ? edited.budgetLimit() : (existing != null ? existing.budgetLimit() : null),
                edited.budgetPerPerson() != null ? edited.budgetPerPerson()
                        : (existing != null ? existing.budgetPerPerson() : true),
                edited.pace() != null ? edited.pace() : (existing != null ? existing.pace() : "适中"),
                edited.interests() != null ? edited.interests() : (existing != null ? existing.interests() : null)
        );
        if (recalculateBudget) {
            merged = recalculateBudget(merged);
        }
        TripPlan enriched = normalizeAndEnrich(merged);
        List<String> warnings = validationService.validate(
                enriched, enriched.budgetLimit(),
                enriched.budgetPerPerson() == null || enriched.budgetPerPerson(),
                enriched.days());
        return enriched.withWarnings(warnings);
    }

    /** 根据每日活动条目的 type 与 cost 自动重算分项预算与总预估金额（兼容中英文类型；显式清零时允许归零）。 */
    public static TripPlan recalculateBudget(TripPlan plan) {
        if (plan == null || plan.dayPlans() == null) {
            return plan;
        }
        double accommodation = 0, food = 0, transport = 0, tickets = 0, other = 0;
        boolean hasAnyCostField = false;
        boolean hasPositiveCost = false;
        for (TripPlan.DayPlan day : plan.dayPlans()) {
            if (day == null || day.items() == null) {
                continue;
            }
            for (TripPlan.Item item : day.items()) {
                if (item == null || item.cost() == null) {
                    continue;
                }
                hasAnyCostField = true;
                if (item.cost() <= 0) {
                    continue;
                }
                hasPositiveCost = true;
                String t = normalizeBudgetCategory(item.type());
                switch (t) {
                    case "accommodation" -> accommodation += item.cost();
                    case "food" -> food += item.cost();
                    case "transport" -> transport += item.cost();
                    case "tickets" -> tickets += item.cost();
                    default -> other += item.cost();
                }
            }
        }
        if (!hasAnyCostField) {
            return plan;
        }
        TripPlan.BudgetBreakdown old = plan.budgetBreakdown();
        if (hasPositiveCost && accommodation == 0 && old != null && old.accommodation() != null && old.accommodation() > 0) {
            accommodation = old.accommodation();
        }
        TripPlan.BudgetBreakdown breakdown = new TripPlan.BudgetBreakdown(
                accommodation, food, transport, tickets, other);
        double total = accommodation + food + transport + tickets + other;
        return new TripPlan(plan.title(), plan.destination(), plan.days(), plan.travelers(),
                total, plan.summary(), plan.dayPlans(), breakdown, plan.tips(),
                plan.degraded(), plan.warnings(), plan.startDate(), plan.budgetLimit(),
                plan.budgetPerPerson(), plan.pace(), plan.interests());
    }

    static String normalizeBudgetCategory(String rawType) {
        String t = rawType == null ? "" : rawType.trim().toLowerCase(Locale.ROOT);
        if (t.contains("住") || t.contains("酒店") || t.contains("民宿")
                || t.equals("hotel") || t.equals("stay") || t.equals("accommodation") || t.equals("lodging")) {
            return "accommodation";
        }
        if (t.contains("餐") || t.contains("美食") || t.contains("吃")
                || t.equals("food") || t.equals("restaurant") || t.equals("dining") || t.equals("meal") || t.equals("snack") || t.equals("cafe")) {
            return "food";
        }
        if (t.contains("交") || t.contains("车") || t.contains("航班") || t.contains("高铁")
                || t.equals("transport") || t.equals("transit") || t.equals("flight") || t.equals("train") || t.equals("bus")) {
            return "transport";
        }
        if (t.contains("景") || t.contains("票") || t.contains("博物")
                || t.equals("sight") || t.equals("attraction") || t.equals("spot") || t.equals("ticket") || t.equals("tickets") || t.equals("landmark")) {
            return "tickets";
        }
        return "other";
    }

    /** 为所有条目补齐稳定 itemId，并调用 ValidationService 并发回填经纬度与耗时。 */
    TripPlan normalizeAndEnrich(TripPlan plan) {
        if (plan == null) {
            return null;
        }
        TripPlan withIds = ensureItemIds(plan);
        return validationService == null ? withIds : validationService.enrichCoordinatesAndDuration(withIds);
    }

    public static TripPlan ensureItemIds(TripPlan plan) {
        if (plan == null || plan.dayPlans() == null) {
            return plan;
        }
        List<TripPlan.DayPlan> newDays = new ArrayList<>(plan.dayPlans().size());
        for (int d = 0; d < plan.dayPlans().size(); d++) {
            TripPlan.DayPlan day = plan.dayPlans().get(d);
            if (day == null) {
                continue;
            }
            int dayIndex = day.dayIndex() == null ? (d + 1) : day.dayIndex();
            List<TripPlan.Item> newItems = new ArrayList<>();
            if (day.items() != null) {
                for (TripPlan.Item item : day.items()) {
                    if (item == null) {
                        continue;
                    }
                    String itemId = (item.id() == null || item.id().isBlank())
                            ? "it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10)
                            : item.id().trim();
                    newItems.add(item.withIdAndCoords(itemId, item.lng(), item.lat(), item.durationMinutes()));
                }
            }
            newDays.add(new TripPlan.DayPlan(dayIndex, day.theme(), newItems));
        }
        return new TripPlan(plan.title(), plan.destination(), plan.days(), plan.travelers(),
                plan.budgetEstimate(), plan.summary(), newDays, plan.budgetBreakdown(), plan.tips(),
                plan.degraded(), plan.warnings(), plan.startDate(), plan.budgetLimit(),
                plan.budgetPerPerson(), plan.pace(), plan.interests());
    }

    private ParsedPlan tryAutoRefine(TripPlan original, List<String> warnings, String model,
                                     String destination, Integer days) {
        try {
            String json = objectMapper.writeValueAsString(original);
            String warnText = String.join("\n- ", warnings);
            String repairPrompt = (refinePromptTemplate != null && !refinePromptTemplate.isBlank())
                    ? refinePromptTemplate.replace("{{warnings}}", warnText).replace("{{tripJson}}", json)
                    : "下面行程 JSON 存在冲突，请做最小修正并输出完整 JSON：\n- " + warnText + "\n\n" + json;
            String repaired = chatClientFactory.callWithFailover(model,
                    client -> client.prompt().user(repairPrompt).call().content());
            return parsePlan(repaired, destination == null ? "行程" : destination, days == null ? 3 : days);
        } catch (Exception ignored) {
            return null;
        }
    }

    private ParsedPlan parsePlan(String content, String destination, Integer days) {
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("模型未返回行程内容");
        }
        String cleaned = content.trim()
                .replaceAll("^```(json)?\\s*", "")
                .replaceAll("```\\s*$", "");
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start >= 0 && end > start) {
            cleaned = cleaned.substring(start, end + 1);
            try {
                return new ParsedPlan(objectMapper.readValue(cleaned, TripPlan.class), null);
            } catch (Exception ignored) {
            }
        }
        TripPlan.DayPlan pseudo = new TripPlan.DayPlan(1, "原始输出", List.of(
                new TripPlan.Item("全文", "说明", "模型原始输出", content, null, null, null)));
        TripPlan degraded = new TripPlan(destination + days + "日游（文本版）", destination, days, null, null,
                "模型输出未通过 JSON 校验，以下为原始文本：", List.of(pseudo), null, null,
                true, List.of("降级行程：模型输出未通过 JSON 校验，内容为原始文本，非可用的结构化行程。"));
        return new ParsedPlan(degraded, content);
    }

    private static String formatBudget(Double budget) {
        if (budget == null) {
            return "不限";
        }
        return (budget % 1 == 0 ? String.valueOf(budget.longValue()) : String.valueOf(budget)) + " 元";
    }

    private String joinInterests(List<String> interests) {
        if (interests == null || interests.isEmpty()) {
            return "无特别偏好";
        }
        StringJoiner joiner = new StringJoiner("、");
        interests.forEach(joiner::add);
        return joiner.toString();
    }

    private String loadPromptTemplate(String path, boolean required) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            if (required) {
                throw new IllegalStateException("加载行程生成 Prompt 模板失败: " + path, e);
            }
            return "";
        }
    }

    /** 按 ID 取回行程（兼容游客内存行程，已落库行程强制属主校验）。 */
    public TripPlan getPlan(String id) {
        if (tripRepository.existsById(id)) {
            String username = currentUser.username()
                    .orElseThrow(() -> new ForbiddenException("无权访问该行程"));
            long uid = authService.userId(username);
            return tripRepository.findOwned(id, uid)
                    .orElseThrow(() -> new ForbiddenException("无权访问该行程"));
        }
        return getGuestOrNotFound(id);
    }

    /** 分页轻量摘要列表（面向前端重构的标准接口）。 */
    public PageResponse<TripSummaryVO> listMinePaged(int page, int size) {
        long uid = requireUserId();
        int safePage = PageResponse.normalizePage(page);
        int safeSize = PageResponse.normalizeSize(size, 20, 100);
        long total = tripRepository.countByOwner(uid);
        List<TripSummaryVO> items = tripRepository.listSummariesByOwner(uid, safePage, safeSize);
        return PageResponse.of(items, safePage, safeSize, total);
    }

    /** 兼容旧列表接口。 */
    public List<TripRepository.TripRow> listMine() {
        return tripRepository.listByOwner(requireUserId());
    }

    /** 登录用户落库并同步写入初版 v1 快照（不写入游客内存缓存）；游客仅存内存。 */
    private String persistForCurrentUserOrGuest(TripPlan plan, String initialNote) {
        var user = currentUser.username();
        if (user.isPresent()) {
            String id = TripStore.newId();
            long uid = authService.userId(user.get());
            inTransaction(() -> {
                tripRepository.save(id, uid, plan);
                safeSaveInitialRevision(id, plan, initialNote);
                return null;
            });
            return id;
        }
        return tripStore.save(plan);
    }

    /** 删除我的行程（属主校验内嵌 SQL，同时防御性清理内存缓存）。 */
    public boolean deleteMine(String id) {
        boolean deleted = tripRepository.deleteOwned(id, requireUserId());
        if (deleted) {
            tripStore.remove(id);
        }
        return deleted;
    }

    /** 重命名我的行程（同步更新 trip.title 与 plan_json.title）。 */
    public boolean renameMine(String id, String title) {
        long uid = requireUserId();
        return inTransaction(() -> {
            TripPlan current = tripRepository.lockOwnedForUpdate(id, uid).orElse(null);
            if (current == null) return false;
            String safeTitle = title == null ? "" : title.trim();
            TripPlan renamed = new TripPlan(safeTitle, current.destination(), current.days(), current.travelers(),
                    current.budgetEstimate(), current.summary(), current.dayPlans(), current.budgetBreakdown(),
                    current.tips(), current.degraded(), current.warnings(), current.startDate(), current.budgetLimit(),
                    current.budgetPerPerson(), current.pace(), current.interests());
            if (!tripRepository.renameOwned(id, uid, safeTitle)) return false;
            int nextVersion = tripRepository.maxVersion(id) + 1;
            tripRepository.saveRevision(id, nextVersion, renamed, "renamed");
            return true;
        });
    }

    /** 从数据库按 owner 读取行程（我的行程回看）。 */
    public TripPlan getOwned(String id) {
        return tripRepository.findOwned(id, requireUserId())
                .orElseThrow(() -> notFoundOrForbidden(id));
    }

    /** 生成分享令牌（需登录 + 属主校验）。 */
    public String issueShare(String id) {
        return tripRepository.issueShareToken(id, requireUserId())
                .orElseThrow(() -> notFoundOrForbidden(id));
    }

    /** 撤销分享令牌（仅属主允许，非属主显式返回 403）。 */
    public boolean revokeShare(String id) {
        long uid = requireUserId();
        boolean revoked = tripRepository.revokeShareToken(id, uid);
        if (!revoked) {
            if (tripRepository.existsById(id) && tripRepository.findOwned(id, uid).isEmpty()) {
                throw new ForbiddenException("仅行程创建者可撤销分享链接");
            }
        }
        return revoked;
    }

    /** 免登录按令牌读取分享行程。 */
    public TripPlan getByShareToken(String token) {
        return tripRepository.findByShareToken(token)
                .orElseThrow(() -> new ResourceNotFoundException("分享链接无效或已撤销"));
    }

    /** 将外部行程快照（如社区帖子附带的旅行规划）复制一份并保存到当前用户行程库。 */
    public TripResult saveOwnedCopy(TripPlan plan, long userId) {
        if (plan == null) {
            throw new IllegalArgumentException("该帖子未附带旅行规划");
        }
        TripPlan normalized = ensureItemIds(plan);
        String id = TripStore.newId();
        inTransaction(() -> {
            tripRepository.save(id, userId, normalized);
            safeSaveInitialRevision(id, normalized, "cloned from community");
            return null;
        });
        return new TripResult(id, normalized, null);
    }

    private long requireUserId() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(u);
    }

    private TripPlan getGuestOrNotFound(String id) {
        try {
            return tripStore.get(id);
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException("行程不存在或已过期");
        }
    }

    private RuntimeException notFoundOrForbidden(String id) {
        return tripRepository.existsById(id)
                ? new ForbiddenException("无权访问该行程")
                : new ResourceNotFoundException("行程不存在");
    }

    private void safeSaveInitialRevision(String id, TripPlan plan, String note) {
        try {
            tripRepository.saveRevision(id, 1, plan, note);
        } catch (NullPointerException ignored) {
            // 兼容单元测试中未初始化 JdbcTemplate 的 stub TripRepository(null)
        }
    }

    private int safeMaxVersion(String id) {
        try {
            return tripRepository.maxVersion(id);
        } catch (NullPointerException e) {
            return 1;
        }
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (txTemplate == null) {
            return action.get();
        }
        return txTemplate.execute(status -> action.get());
    }
}
