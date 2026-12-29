package com.travel.planner.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.TripDetailVO;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripUpdateRequest;
import com.travel.planner.dto.WorkspacePlanRequest;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.ConversationRepository;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import com.travel.planner.tools.WebSearchTools;
import com.travel.planner.util.SseUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AI 智能规划工作台核心服务：
 * - 单次对话流式输出自然语言回复 + 结构化行程草案同步刷新（SSE: meta / status / token / plan / done）
 * - 草案暂存于 WorkspaceDraftStore（按用户隔离），确认满意后点击「保存至我的行程」才正式持久化
 * - 自动云端/本地模型故障转移、自动知识库 RAG 与联网补充、自动地理编码与可行性校验
 */
@Service
public class WorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceService.class);
    private static final String MARKER_JSON = "<<<TRIP_JSON>>>";
    private static final String MARKER_NO_PLAN = "<<<NO_PLAN>>>";
    private static final int LOOKAHEAD = 18;

    private final ChatClientFactory chatClientFactory;
    private final ChatMemory chatMemory;
    private final RagService ragService;
    private final WebSearchTools webSearchTools;
    private final ValidationService validationService;
    private final TripDiffService tripDiffService;
    private final TripService tripService;
    private final TripRepository tripRepository;
    private final ConversationRepository conversationRepository;
    private final DestinationService destinationService;
    private final TravelPostRepository postRepository;
    private final WorkspaceDraftStore draftStore;
    private final AuthService authService;
    private final CurrentUser currentUser;
    private final ObjectMapper mapper;
    private final String workspaceSystemPrompt;

    public WorkspaceService(ChatClientFactory chatClientFactory,
                            ChatMemory chatMemory,
                            RagService ragService,
                            ObjectProvider<WebSearchTools> webSearchToolsProvider,
                            ValidationService validationService,
                            TripDiffService tripDiffService,
                            TripService tripService,
                            TripRepository tripRepository,
                            ConversationRepository conversationRepository,
                            DestinationService destinationService,
                            TravelPostRepository postRepository,
                            WorkspaceDraftStore draftStore,
                            AuthService authService,
                            CurrentUser currentUser,
                            ObjectMapper mapper) {
        this.chatClientFactory = chatClientFactory;
        this.chatMemory = chatMemory;
        this.ragService = ragService;
        this.webSearchTools = webSearchToolsProvider == null ? null : webSearchToolsProvider.getIfAvailable();
        this.validationService = validationService;
        this.tripDiffService = tripDiffService;
        this.tripService = tripService;
        this.tripRepository = tripRepository;
        this.conversationRepository = conversationRepository;
        this.destinationService = destinationService;
        this.postRepository = postRepository;
        this.draftStore = draftStore;
        this.authService = authService;
        this.currentUser = currentUser;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.workspaceSystemPrompt = loadPrompt();
    }

    /** 校验会话与草案归属（在建立 SSE 前于同步请求线程执行）。 */
    public Long assertAccess(WorkspacePlanRequest request, String authUsername) {
        Long uid = (authUsername != null && !authUsername.isBlank())
                ? authService.userId(authUsername)
                : null;
        Optional<Long> convOwner = conversationRepository.ownerOf(request.conversationId());
        if (convOwner.isPresent() && (uid == null || !convOwner.get().equals(uid))) {
            throw new ForbiddenException("无权访问该会话");
        }
        if (request.draftId() != null) {
            draftStore.find(request.draftId()).ifPresent(rec -> {
                if (rec.ownerId() != null && (uid == null || !rec.ownerId().equals(uid))) {
                    throw new ForbiddenException("无权访问该规划草案");
                }
            });
        }
        if (request.sourceTripId() != null) {
            if (uid == null || tripRepository.findOwned(request.sourceTripId(), uid).isEmpty()) {
                throw new ForbiddenException("无权调整该行程");
            }
        }
        return uid;
    }

    /** 从已有行程创建一个工作台草案，供「我的行程 → 对话调整」无缝进入。 */
    public Map<String, Object> createDraftFromTrip(String tripId) {
        long uid = requireUserId();
        TripPlan plan = tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> tripRepository.existsById(tripId)
                        ? new ForbiddenException("无权访问该行程")
                        : new ResourceNotFoundException("行程不存在"));
        WorkspaceDraftStore.DraftRecord rec = draftStore.put(null, uid, tripId, tripRepository.maxVersion(tripId), plan);
        return buildDraftPayload(rec, null);
    }

    /** 从精选参考路线模板创建一个工作台草案，供「城市目的地详情 → 套用此路线」直接载入。 */
    public Map<String, Object> createDraftFromTemplate(String templateId) {
        long uid = requireUserId();
        TripPlan plan = destinationService.findTemplatePlan(templateId);
        WorkspaceDraftStore.DraftRecord rec = draftStore.put(null, uid, null, plan);
        return buildDraftPayload(rec, null);
    }

    /** 从社区帖子附带的行程创建一个工作台草案，并累加帖子复刻人数（供「一键复刻同款行程」使用）。 */
    public Map<String, Object> createDraftFromPost(String postId) {
        long uid = requireUserId();
        TravelPostRepository.PostView post = postRepository.findById(postId, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(post.visibility()) && !post.isMine()) {
            throw new ForbiddenException("无权复刻该私密帖子中的行程");
        }
        if (post.tripPlan() == null) {
            throw new IllegalArgumentException("该帖子未附带结构化旅行规划");
        }
        TripPlan copied = TripService.ensureItemIds(TripService.recalculateBudget(post.tripPlan()));
        WorkspaceDraftStore.DraftRecord rec = draftStore.put(null, uid, null, null, postId, copied);
        return buildDraftPayload(rec, null);
    }

    /** 读取工作台草案（刷新恢复）。 */
    public Map<String, Object> getDraft(String draftId) {
        Long uid = currentUser.username().map(authService::userId).orElse(null);
        WorkspaceDraftStore.DraftRecord rec = draftStore.find(draftId)
                .orElseThrow(() -> new ResourceNotFoundException("规划草案不存在或已过期"));
        if (rec.ownerId() != null && (uid == null || !rec.ownerId().equals(uid))) {
            throw new ForbiddenException("无权访问该规划草案");
        }
        return buildDraftPayload(rec, null);
    }

    /** 按会话 ID 恢复当前用户最近保存的工作台草案。 */
    public Map<String, Object> getDraftByConversation(String conversationId) {
        long uid = requireUserId();
        WorkspaceDraftStore.DraftRecord rec = draftStore.findLatestByConversation(conversationId, uid)
                .orElseThrow(() -> new ResourceNotFoundException("该对话暂无关联的行程草案"));
        return buildDraftPayload(rec, null);
    }

    /** 将工作台草案正式保存至「我的行程」（新建或更新原行程并写入版本历史）。 */
    public TripDetailVO saveDraft(String draftId, boolean saveAsNew, String note) {
        long uid = requireUserId();
        WorkspaceDraftStore.DraftRecord rec = draftStore.find(draftId)
                .orElseThrow(() -> new ResourceNotFoundException("规划草案不存在或已过期，请重新生成"));
        if (rec.ownerId() != null && !rec.ownerId().equals(uid)) {
            throw new ForbiddenException("无权保存他人的规划草案");
        }
        TripPlan plan = rec.plan();
        if (plan == null || plan.dayPlans() == null || plan.dayPlans().isEmpty()) {
            throw new IllegalArgumentException("当前草案尚未生成有效日程，无法保存");
        }
        String saveNote = (note == null || note.isBlank())
                ? (rec.sourceTripId() != null && !saveAsNew ? "AI 工作台对话调整" : "AI 工作台保存")
                : note.trim();
        TripUpdateRequest req = new TripUpdateRequest(plan, saveNote, true, rec.sourceTripVersion());

        TripDetailVO saved;
        if (rec.sourceTripId() != null && !saveAsNew) {
            saved = tripService.updateOwned(rec.sourceTripId(), req);
        } else {
            saved = tripService.createManual(req);
            if (rec.sourcePostId() != null && !rec.sourcePostId().isBlank()) {
                try {
                    postRepository.incrementCloneCount(rec.sourcePostId());
                } catch (Exception e) {
                    log.warn("累加帖子复刻计数失败: {}", e.toString());
                }
            }
        }
        // 更新草案关联到最新落库行程 ID，后续若继续对话修改可直接演进（并清除 sourcePostId 防止重复计数）
        draftStore.put(rec.draftId(), uid, saved.id(), saved.version(), null, saved.plan());
        return saved;
    }

    /** 流式执行一轮工作台对话并同步生成/更新右侧结构化行程草案。 */
    public void streamPlan(WorkspacePlanRequest request, SseEmitter emitter, String authUsername) {
        final Long uid;
        try {
            uid = assertAccess(request, authUsername);
        } catch (ForbiddenException e) {
            SseUtil.send(emitter, "error", e.getMessage());
            SseUtil.complete(emitter);
            return;
        }

        // 解析基线行程（优先当前 draftId，其次 sourceTripId）
        WorkspaceDraftStore.DraftRecord existingDraft = request.draftId() != null
                ? draftStore.find(request.draftId()).orElse(null)
                : null;
        String effectiveSourceTripId = existingDraft != null ? existingDraft.sourceTripId() : request.sourceTripId();
        TripPlan basePlan = existingDraft != null ? existingDraft.plan() : null;
        if (basePlan == null && effectiveSourceTripId != null && uid != null) {
            basePlan = tripRepository.findOwned(effectiveSourceTripId, uid).orElse(null);
        }
        final String draftId = existingDraft != null ? existingDraft.draftId() : WorkspaceDraftStore.newDraftId();
        final Integer sourceTripVersion = existingDraft != null ? existingDraft.sourceTripVersion()
                : (effectiveSourceTripId == null || uid == null ? null : tripRepository.maxVersion(effectiveSourceTripId));
        final String mode = basePlan != null ? "revise" : "create";
        final String memKey = "ws:" + (uid == null ? "g:" : "u:" + uid + ":") + request.conversationId();

        if (uid != null) {
            hydrateMemoryIfEmpty(request.conversationId(), memKey);
            try {
                conversationRepository.ensure(request.conversationId(), uid);
                conversationRepository.append(request.conversationId(), "user", request.message());
            } catch (Exception e) {
                log.warn("工作台用户消息落库失败: {}", e.toString());
            }
        }

        try {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("conversationId", request.conversationId());
            meta.put("draftId", draftId);
            meta.put("sourceTripId", effectiveSourceTripId == null ? "" : effectiveSourceTripId);
            meta.put("mode", mode);
            if (!SseUtil.send(emitter, "meta", meta)) {
                SseUtil.complete(emitter);
                return;
            }
            SseUtil.send(emitter, "status", Map.of("stage", "retrieving", "text", "正在检索攻略与目的地信息…"));

            String destHint = resolveDestinationHint(request, basePlan);
            String ragQuery = (destHint.isBlank() ? "" : destHint + " ") + request.message();
            String ragContext = destHint.isBlank()
                    ? ragService.retrieveContext(ragQuery, 600)
                    : ragService.retrieveContext(ragQuery, 600, destHint);
            if (ragContext.isBlank() && webSearchTools != null && !destHint.isBlank()) {
                String web = webSearchTools.searchSummary(destHint + " 旅游攻略 景点 美食");
                if (web != null && !web.isBlank()) {
                    ragContext = "（联网补充信息）\n" + web;
                }
            }

            String turnSystemPrompt = buildTurnSystemPrompt(ragContext, request.preferences(), basePlan);
            SseUtil.send(emitter, "status", Map.of("stage", "planning",
                    "text", "revise".equals(mode) ? "正在按你的想法局部调整行程…" : "正在生成专属行程草案…"));

            String primaryRoute = chatClientFactory.resolveModelKey("auto");
            boolean allowFailover = chatClientFactory.shouldFailover("auto");
            executeStream(primaryRoute, allowFailover, request, turnSystemPrompt, memKey,
                    uid, draftId, effectiveSourceTripId, sourceTripVersion, basePlan, emitter);
        } catch (Exception e) {
            log.error("工作台规划处理失败", e);
            SseUtil.send(emitter, "error", "规划暂时无法完成，请稍后重试");
            SseUtil.complete(emitter);
        }
    }

    private void executeStream(String route,
                               boolean allowFailover,
                               WorkspacePlanRequest request,
                               String turnSystemPrompt,
                               String memKey,
                               Long uid,
                               String draftId,
                               String sourceTripId,
                               Integer sourceTripVersion,
                               TripPlan basePlan,
                               SseEmitter emitter) {
        ChatClient client = chatClientFactory.getClient(route);
        var spec = client.prompt()
                .system(turnSystemPrompt)
                .user(request.message())
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, memKey));

        StringBuilder full = new StringBuilder();
        AtomicInteger emittedLen = new AtomicInteger(0);
        AtomicBoolean markerSeen = new AtomicBoolean(false);
        AtomicBoolean disconnected = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Disposable> subRef = new AtomicReference<>();
        AtomicReference<Throwable> streamErr = new AtomicReference<>();

        Runnable abortStream = () -> {
            disconnected.set(true);
            Disposable d = subRef.get();
            if (d != null && !d.isDisposed()) {
                d.dispose();
            }
            latch.countDown();
            SseUtil.complete(emitter);
        };
        emitter.onTimeout(abortStream);
        emitter.onError(ex -> abortStream.run());
        emitter.onCompletion(() -> {
            disconnected.set(true);
            Disposable d = subRef.get();
            if (d != null && !d.isDisposed()) {
                d.dispose();
            }
            latch.countDown();
        });

        try {
            Disposable sub = spec.stream().chatResponse()
                    .takeWhile(cr -> !disconnected.get())
                    .subscribe(
                            cr -> {
                                if (disconnected.get() || cr.getResult() == null || cr.getResult().getOutput() == null) {
                                    return;
                                }
                                String chunk = cr.getResult().getOutput().getText();
                                if (chunk == null || chunk.isEmpty()) {
                                    return;
                                }
                                full.append(chunk);
                                if (markerSeen.get()) {
                                    return;
                                }
                                int idxJson = full.indexOf(MARKER_JSON);
                                int idxNo = full.indexOf(MARKER_NO_PLAN);
                                int markerIdx = pickEarlierIndex(idxJson, idxNo);
                                if (markerIdx >= 0) {
                                    if (markerIdx > emittedLen.get()) {
                                        String tail = full.substring(emittedLen.get(), markerIdx);
                                        if (!tail.isEmpty() && !SseUtil.send(emitter, "token", tail)) {
                                            abortStream.run();
                                            return;
                                        }
                                        emittedLen.set(markerIdx);
                                    }
                                    markerSeen.set(true);
                                    if (idxJson >= 0 && (idxNo < 0 || idxJson < idxNo)) {
                                        SseUtil.send(emitter, "status", Map.of("stage", "enriching", "text", "正在同步路线地图与预算明细…"));
                                    }
                                    return;
                                }
                                int safeEnd = full.length() - LOOKAHEAD;
                                if (safeEnd > emittedLen.get()) {
                                    String delta = full.substring(emittedLen.get(), safeEnd);
                                    if (!SseUtil.send(emitter, "token", delta)) {
                                        abortStream.run();
                                        return;
                                    }
                                    emittedLen.set(safeEnd);
                                }
                            },
                            err -> {
                                streamErr.set(err);
                                latch.countDown();
                            },
                            latch::countDown
                    );
            subRef.set(sub);
            if (disconnected.get()) {
                sub.dispose();
                latch.countDown();
            }
            while (!latch.await(2, TimeUnit.SECONDS)) {
                if (disconnected.get()) {
                    abortStream.run();
                    break;
                }
                if (!SseUtil.sendHeartbeat(emitter)) {
                    log.debug("工作台客户端已断开，取消上游模型流式请求");
                    abortStream.run();
                    break;
                }
            }
            if (disconnected.get()) {
                SseUtil.complete(emitter);
                return;
            }
            if (streamErr.get() != null) {
                Throwable err = streamErr.get();
                throw (err instanceof Exception ex) ? ex : new RuntimeException(err);
            }
            finishStream(route, request, full.toString(), emittedLen.get(), markerSeen.get(),
                    memKey, uid, draftId, sourceTripId, sourceTripVersion, basePlan, emitter);
        } catch (Exception e) {
            if (disconnected.get()) {
                SseUtil.complete(emitter);
                return;
            }
            if (allowFailover && ChatClientFactory.QWEN.equals(route) && emittedLen.get() == 0) {
                log.warn("云端模型不可用，工作台自动切换本地模型: {}", e.getMessage());
                chatClientFactory.markCloudFailure(e);
                removeTrailingOrphanUserMessage(memKey, request.message());
                executeStream(ChatClientFactory.OLLAMA, false, request, turnSystemPrompt, memKey,
                        uid, draftId, sourceTripId, sourceTripVersion, basePlan, emitter);
                return;
            }
            log.error("工作台流式输出异常", e);
            SseUtil.send(emitter, "error", "规划服务暂时繁忙，请稍后重试");
            SseUtil.complete(emitter);
        }
    }

    private void finishStream(String route,
                              WorkspacePlanRequest request,
                              String fullText,
                              int alreadyEmitted,
                              boolean markerSeen,
                              String memKey,
                              Long uid,
                              String draftId,
                              String sourceTripId,
                              Integer sourceTripVersion,
                              TripPlan basePlan,
                              SseEmitter emitter) {
        int idxJson = fullText.indexOf(MARKER_JSON);
        int idxNo = fullText.indexOf(MARKER_NO_PLAN);
        int markerIdx = pickEarlierIndex(idxJson, idxNo);

        String replyText;
        String jsonRaw = null;
        if (markerIdx >= 0) {
            replyText = fullText.substring(0, markerIdx).trim();
            if (idxJson >= 0 && (idxNo < 0 || idxJson < idxNo)) {
                jsonRaw = fullText.substring(idxJson + MARKER_JSON.length()).trim();
            }
        } else {
            // 兜底：若模型直接输出了 JSON 对象或未带分隔符
            int braceIdx = fullText.indexOf("{\"title\"");
            if (braceIdx > 0) {
                replyText = fullText.substring(0, braceIdx).trim();
                jsonRaw = fullText.substring(braceIdx).trim();
            } else {
                replyText = fullText.trim();
            }
        }

        if (!markerSeen) {
            int endIdx = markerIdx >= 0 ? markerIdx : replyText.length();
            if (endIdx > alreadyEmitted) {
                SseUtil.send(emitter, "token", fullText.substring(alreadyEmitted, endIdx));
            }
        }

        if (ChatClientFactory.QWEN.equals(route) && !replyText.isEmpty()) {
            chatClientFactory.markCloudSuccess();
        }
        // 用纯净自然语言替换内存与数据库记录，避免整包 JSON 污染多轮对话记忆
        sanitizeLastAssistantMemory(memKey, replyText);
        if (uid != null && !replyText.isEmpty()) {
            try {
                conversationRepository.append(request.conversationId(), "assistant", replyText);
            } catch (Exception e) {
                log.warn("工作台助手消息落库失败: {}", e.toString());
            }
        }

        boolean hasPlan = false;
        if (jsonRaw != null && !jsonRaw.isBlank()) {
            TripPlan parsed = parseStrictPlan(jsonRaw);
            if (parsed == null) {
                try {
                    String repairPrompt = "请仅输出修复后的合法行程 JSON 对象，不要包含任何解释或 Markdown 代码块：\n\n" + jsonRaw;
                    String repaired = chatClientFactory.callWithFailover("auto",
                            c -> c.prompt().user(repairPrompt).call().content());
                    parsed = parseStrictPlan(repaired);
                } catch (Exception ex) {
                    log.warn("工作台行程 JSON 自动修复失败: {}", ex.getMessage());
                }
            }
            if (parsed != null) {
                TripPlan enriched = finalizePlan(parsed, request.preferences(), basePlan);
                TripDiffService.Diff diff = basePlan != null ? tripDiffService.diff(basePlan, enriched) : null;
                String preservedSourcePostId = draftStore.find(draftId)
                        .map(WorkspaceDraftStore.DraftRecord::sourcePostId)
                        .orElse(null);
                WorkspaceDraftStore.DraftRecord savedRec = draftStore.put(
                        draftId, uid, sourceTripId, sourceTripVersion, preservedSourcePostId, request.conversationId(), enriched);
                SseUtil.send(emitter, "plan", buildDraftPayload(savedRec, diff));
                hasPlan = true;
            }
        }

        SseUtil.send(emitter, "done", Map.of(
                "conversationId", request.conversationId(),
                "draftId", draftId,
                "hasPlan", hasPlan));
        SseUtil.complete(emitter);
    }

    private TripPlan finalizePlan(TripPlan parsed, WorkspacePlanRequest.Preferences pref, TripPlan basePlan) {
        String startDate = pref != null && notBlank(pref.startDate()) ? pref.startDate()
                : (notBlank(parsed.startDate()) ? parsed.startDate() : (basePlan != null ? basePlan.startDate() : null));
        Double budgetLimit = pref != null && pref.budget() != null && pref.budget() > 0 ? pref.budget()
                : (parsed.budgetLimit() != null ? parsed.budgetLimit() : (basePlan != null ? basePlan.budgetLimit() : null));
        Boolean perPerson = parsed.budgetPerPerson() != null ? parsed.budgetPerPerson()
                : (basePlan != null && basePlan.budgetPerPerson() != null ? basePlan.budgetPerPerson() : true);
        String pace = pref != null && notBlank(pref.pace()) ? pref.pace()
                : (notBlank(parsed.pace()) ? parsed.pace() : (basePlan != null ? basePlan.pace() : "适中"));
        List<String> interests = pref != null && pref.interests() != null && !pref.interests().isEmpty() ? pref.interests()
                : (parsed.interests() != null && !parsed.interests().isEmpty() ? parsed.interests()
                : (basePlan != null ? basePlan.interests() : List.of()));

        TripPlan merged = parsed.withConstraints(startDate, budgetLimit, perPerson, pace, interests);
        merged = TripService.recalculateBudget(merged);
        merged = TripService.ensureItemIds(merged);
        if (validationService != null) {
            merged = validationService.enrichCoordinatesAndDuration(merged);
            List<String> warnings = validationService.validate(
                    merged, merged.budgetLimit(),
                    merged.budgetPerPerson() == null || merged.budgetPerPerson(),
                    merged.days());
            merged = merged.withWarnings(warnings);
        }
        return merged;
    }

    private Map<String, Object> buildDraftPayload(WorkspaceDraftStore.DraftRecord rec, TripDiffService.Diff diff) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draftId", rec.draftId());
        out.put("sourceTripId", rec.sourceTripId() == null ? "" : rec.sourceTripId());
        if (rec.sourceTripVersion() != null) {
            out.put("sourceTripVersion", rec.sourceTripVersion());
        }
        out.put("plan", rec.plan());
        out.put("status", diff != null ? "updated" : "created");
        out.put("routeStats", computeRouteStats(rec.plan()));
        out.put("updatedAt", rec.updatedAt().toString());
        if (diff != null) {
            out.put("diff", diff);
        }
        return out;
    }

    /** 基于真实回填坐标计算行程点位数与估算总里程（km）。 */
    static Map<String, Object> computeRouteStats(TripPlan plan) {
        int stopCount = 0;
        double totalKm = 0.0;
        Double prevLng = null;
        Double prevLat = null;
        if (plan != null && plan.dayPlans() != null) {
            for (TripPlan.DayPlan day : plan.dayPlans()) {
                if (day == null || day.items() == null) continue;
                for (TripPlan.Item item : day.items()) {
                    if (item == null) continue;
                    stopCount++;
                    if (item.lng() != null && item.lat() != null) {
                        if (prevLng != null && prevLat != null) {
                            totalKm += haversineKm(prevLat, prevLng, item.lat(), item.lng());
                        }
                        prevLng = item.lng();
                        prevLat = item.lat();
                    }
                }
            }
        }
        return Map.of(
                "stopCount", stopCount,
                "estimatedKm", Math.round(totalKm * 10.0) / 10.0);
    }

    private static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private String buildTurnSystemPrompt(String ragContext, WorkspacePlanRequest.Preferences pref, TripPlan basePlan) {
        StringBuilder sb = new StringBuilder(workspaceSystemPrompt);
        if (pref != null) {
            sb.append("\n\n## 用户基础偏好设置\n");
            if (notBlank(pref.origin())) sb.append("- 出发地：").append(pref.origin()).append('\n');
            if (notBlank(pref.destination())) sb.append("- 目的地：").append(pref.destination()).append('\n');
            if (pref.days() != null && pref.days() > 0) sb.append("- 出行天数：").append(pref.days()).append(" 天\n");
            if (notBlank(pref.travelers())) sb.append("- 同行人数：").append(pref.travelers()).append('\n');
            if (pref.budget() != null && pref.budget() > 0) sb.append("- 人均预算上限：¥").append(pref.budget().intValue()).append('\n');
            if (notBlank(pref.startDate())) sb.append("- 出发日期：").append(pref.startDate()).append('\n');
            if (notBlank(pref.pace())) sb.append("- 行程节奏：").append(pref.pace()).append('\n');
            if (pref.interests() != null && !pref.interests().isEmpty()) {
                sb.append("- 偏好标签：").append(String.join("、", pref.interests())).append('\n');
            }
        }
        if (basePlan != null) {
            try {
                sb.append("\n\n## 当前已有行程草案（请在此基础上按用户本轮指令精准修改，未提及部分尽量保留）\n");
                sb.append(mapper.writeValueAsString(basePlan));
            } catch (Exception ignored) {
            }
        }
        if (ragContext != null && !ragContext.isBlank()) {
            sb.append("\n\n## 攻略知识库参考资料\n").append(ragContext);
        }
        return sb.toString();
    }

    private String resolveDestinationHint(WorkspacePlanRequest request, TripPlan basePlan) {
        if (request.preferences() != null && notBlank(request.preferences().destination())) {
            return request.preferences().destination().trim();
        }
        if (basePlan != null && notBlank(basePlan.destination())) {
            return basePlan.destination().trim();
        }
        return "";
    }

    private TripPlan parseStrictPlan(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim().replaceAll("^```(json)?\\s*", "").replaceAll("```\\s*$", "");
        int s = cleaned.indexOf('{');
        int e = cleaned.lastIndexOf('}');
        if (s >= 0 && e > s) {
            try {
                TripPlan parsed = mapper.readValue(cleaned.substring(s, e + 1), TripPlan.class);
                if (parsed.dayPlans() != null && !parsed.dayPlans().isEmpty()) {
                    return parsed;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void hydrateMemoryIfEmpty(String conversationId, String memKey) {
        try {
            List<Message> existing = chatMemory.get(memKey);
            if (existing != null && !existing.isEmpty()) return;
            List<Map<String, String>> recent = conversationRepository.recentMessages(conversationId, 16);
            if (recent == null || recent.isEmpty()) return;
            List<Message> restored = new ArrayList<>();
            for (Map<String, String> row : recent) {
                String content = row.get("content");
                if (content == null || content.isBlank()) continue;
                if ("user".equals(row.get("role"))) restored.add(new UserMessage(content));
                else if ("assistant".equals(row.get("role"))) restored.add(new AssistantMessage(content));
            }
            if (!restored.isEmpty()) chatMemory.add(memKey, restored);
        } catch (Exception ignored) {
        }
    }

    private void removeTrailingOrphanUserMessage(String memKey, String rawMessage) {
        try {
            List<Message> existing = chatMemory.get(memKey);
            if (existing == null || existing.isEmpty()) return;
            Message last = existing.get(existing.size() - 1);
            if (last instanceof UserMessage && rawMessage != null && rawMessage.equals(last.getText())) {
                List<Message> trimmed = new ArrayList<>(existing.subList(0, existing.size() - 1));
                chatMemory.clear(memKey);
                if (!trimmed.isEmpty()) chatMemory.add(memKey, trimmed);
            }
        } catch (Exception ignored) {
        }
    }

    private void sanitizeLastAssistantMemory(String memKey, String cleanReply) {
        try {
            List<Message> existing = chatMemory.get(memKey);
            if (existing == null || existing.isEmpty()) return;
            List<Message> updated = new ArrayList<>(existing);
            for (int i = updated.size() - 1; i >= 0; i--) {
                if (updated.get(i) instanceof AssistantMessage) {
                    updated.set(i, new AssistantMessage(cleanReply));
                    chatMemory.clear(memKey);
                    chatMemory.add(memKey, updated);
                    break;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private long requireUserId() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(u);
    }

    private static int pickEarlierIndex(int a, int b) {
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private String loadPrompt() {
        try {
            return new ClassPathResource("prompts/workspace-plan.md").getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "你是 AI 旅行规划助手。先输出自然语言回复，再另起一行输出 <<<TRIP_JSON>>> 和严格合法的行程 JSON。";
        }
    }
}
