package com.travel.planner.controller;

import com.travel.planner.dto.TripDetailVO;
import com.travel.planner.dto.WorkspacePlanRequest;
import com.travel.planner.service.WorkspaceService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * AI 智能规划工作台接口（左栏多轮对话 + 右栏结构化行程草案实时同步 + 显式保存至我的行程）。
 */
@RestController
@RequestMapping("/api/workspace")
public class WorkspaceController {

    private final WorkspaceService workspaceService;
    private final ExecutorService sseExecutor;

    public record SaveDraftRequest(Boolean saveAsNew, String note) {
    }

    public WorkspaceController(WorkspaceService workspaceService,
                               @Qualifier("sseExecutor") ExecutorService sseExecutor) {
        this.workspaceService = workspaceService;
        this.sseExecutor = sseExecutor;
    }

    /** 流式规划/微调：实时推送自然语言 token 与结构化行程草案 plan 事件。 */
    @PostMapping(value = "/plan/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter planStream(@Valid @RequestBody WorkspacePlanRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String username = (auth != null && auth.isAuthenticated()
                && !"anonymousUser".equals(auth.getPrincipal())) ? auth.getName() : null;
        workspaceService.assertAccess(request, username);

        SseEmitter emitter = new SseEmitter(300_000L);
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> emitter.complete());
        CompletableFuture.runAsync(() -> workspaceService.streamPlan(request, emitter, username), sseExecutor);
        return emitter;
    }

    /** 获取工作台当前草案（页面刷新恢复）。 */
    @GetMapping("/draft/{draftId}")
    public Map<String, Object> getDraft(@PathVariable String draftId) {
        return workspaceService.getDraft(draftId);
    }

    /** 按历史对话 ID 恢复最近关联的规划草案。 */
    @GetMapping("/draft-by-conversation/{conversationId}")
    public Map<String, Object> getDraftByConversation(@PathVariable String conversationId) {
        return workspaceService.getDraftByConversation(conversationId);
    }

    /** 从已有已保存行程载入工作台草案（供「我的行程 → 对话调整」无缝进入）。 */
    @PostMapping("/from-trip/{tripId}")
    public Map<String, Object> fromTrip(@PathVariable String tripId) {
        return workspaceService.createDraftFromTrip(tripId);
    }

    /** 从城市目的地参考路线模板载入工作台草案（供「套用此路线」直接进入工作台微调或保存）。 */
    @PostMapping("/from-template/{templateId}")
    public Map<String, Object> fromTemplate(@PathVariable String templateId) {
        return workspaceService.createDraftFromTemplate(templateId);
    }

    /** 从社区攻略帖子附带的行程载入工作台草案（供「一键复刻同款行程」直接进入微调）。 */
    @PostMapping("/from-post/{postId}")
    public Map<String, Object> fromPost(@PathVariable String postId) {
        return workspaceService.createDraftFromPost(postId);
    }

    /** 将工作台草案正式保存至「我的行程」（新建或更新已有行程版本）。 */
    @PostMapping("/draft/{draftId}/save")
    public TripDetailVO saveDraft(@PathVariable String draftId,
                                  @RequestBody(required = false) SaveDraftRequest body) {
        boolean saveAsNew = body != null && Boolean.TRUE.equals(body.saveAsNew());
        String note = body == null ? null : body.note();
        return workspaceService.saveDraft(draftId, saveAsNew, note);
    }
}
