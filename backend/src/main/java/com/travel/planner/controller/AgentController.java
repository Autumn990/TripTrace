package com.travel.planner.controller;

import com.travel.planner.dto.AgentRequest;
import com.travel.planner.dto.AgentToTripRequest;
import com.travel.planner.service.AgentService;
import com.travel.planner.service.TripService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * ReAct 规划 Agent 接口（SSE 流式推送 + 一键转为结构化行程）。
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;
    private final TripService tripService;
    private final ExecutorService sseExecutor;

    public AgentController(AgentService agentService,
                           TripService tripService,
                           @Qualifier("sseExecutor") ExecutorService sseExecutor) {
        this.agentService = agentService;
        this.tripService = tripService;
        this.sseExecutor = sseExecutor;
    }

    /** 运行一次 ReAct 规划，全过程以 SSE 事件流实时回推（支持按用户隔离的多轮澄清续接）。 */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter plan(@Valid @RequestBody AgentRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String username = (auth != null && auth.isAuthenticated()
                && !"anonymousUser".equals(auth.getPrincipal())) ? auth.getName() : null;
        SseEmitter emitter = new SseEmitter(600_000L);
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> emitter.complete());
        CompletableFuture.runAsync(() -> agentService.runPlan(request, emitter, username), sseExecutor);
        return emitter;
    }

    /** 将 Agent 规划文本一键转换为结构化 TripPlan，经校验后保存并返回行程 ID。 */
    @PostMapping("/to-trip")
    public TripService.TripResult toTrip(@Valid @RequestBody AgentToTripRequest body) {
        return tripService.structureFromAgent(body.goal(), body.content(), body.model());
    }
}
