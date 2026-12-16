package com.travel.planner.service;

import com.travel.planner.dto.AgentRequest;
import com.travel.planner.tools.ToolRegistry;
import com.travel.planner.util.SseUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ReAct 规划 Agent：显式「思考(Reasoning) - 行动(Acting) - 观察(Observe)」循环。
 * <p>
 * 通过 internalToolExecutionEnabled(false) 关闭框架内部工具自动执行，
 * 由本服务手动驱动循环并逐步推送 SSE 事件（thought/action/observation），
 * 达到最大执行轮数后强制总结收尾。
 * <p>
 * 上游：AgentController 的 POST /api/agent/stream，经 sseExecutor 线程池异步执行；
 * 下游：ChatClientFactory（取原始 ChatModel）、ToolRegistry（本地 + MCP 工具回调）、
 * ToolCallingManager（手动执行工具）。SSE 事件的消费方为前端 static/js/app.js 的 Agent 面板。
 */
@Service
public class AgentService {

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);

    private final ChatClientFactory chatClientFactory;
    private final ToolRegistry toolRegistry;
    private final ToolCallingManager toolCallingManager;
    private final int defaultMaxRounds;
    private final String agentSystemPrompt;
    /** 多轮需求澄清临时上下文（LRU 限容 200 条，避免内存增长）。 */
    private final Map<String, String> pendingGoals = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 200;
                }
            });

    /**
     * 注入依赖；系统提示词在 Bean 创建期一次性加载（loadPrompt），避免每次请求重复读文件。
     *
     * @param defaultMaxRounds 配置项 travel.agent.max-rounds 的缺省轮数上限（默认 8）
     */
    public AgentService(ChatClientFactory chatClientFactory,
                        ToolRegistry toolRegistry,
                        ToolCallingManager toolCallingManager,
                        @Value("${travel.agent.max-rounds:8}") int defaultMaxRounds) {
        this.chatClientFactory = chatClientFactory;
        this.toolRegistry = toolRegistry;
        this.toolCallingManager = toolCallingManager;
        this.defaultMaxRounds = defaultMaxRounds;
        this.agentSystemPrompt = loadPrompt();
    }

    /** 兼容旧双参调用（游客态）。 */
    public void runPlan(AgentRequest request, SseEmitter emitter) {
        runPlan(request, emitter, null);
    }

    /**
     * ReAct 循环主流程，SSE 事件流：
     * round -> thought -> action -> observation -> ... -> final -> done
     *
     * @param request      规划请求（goal 目标、model 模型键、可选 maxRounds）
     * @param emitter      Controller 创建并移交本线程的 SSE 通道，finally 保证释放
     * @param authUsername 已登录用户名（游客为 null），用于按用户隔离多轮澄清上下文
     */
    public void runPlan(AgentRequest request, SseEmitter emitter, String authUsername) {
        try {
            String sessionId = (request.sessionId() != null && !request.sessionId().isBlank())
                    ? request.sessionId().trim()
                    : "ag-" + UUID.randomUUID().toString().substring(0, 8);
            String goalKey = (authUsername != null && !authUsername.isBlank())
                    ? "u:" + authUsername.trim() + ":" + sessionId
                    : "g:" + sessionId;
            String prev = pendingGoals.get(goalKey);
            String effectiveGoal = (prev != null && !prev.isBlank())
                    ? prev + "；补充信息：" + request.goal().trim()
                    : request.goal().trim();

            // 多轮需求澄清——目标缺少关键要素时保存上下文并反问，用户补充后带同一 sessionId 续接
            String missing = clarifyMissing(effectiveGoal);
            if (!missing.isEmpty()) {
                pendingGoals.put(goalKey, effectiveGoal);
                String question = "请先补充以下信息，我再为你规划：" + missing +
                        "。例如：'杭州 3 天，人均 2000 元，喜欢历史人文'（直接在下方补充发送即可续接）。";
                SseUtil.send(emitter, "clarify", Map.of(
                        "missing", missing,
                        "question", question,
                        "sessionId", sessionId));
                SseUtil.send(emitter, "final", Map.of("round", 0, "content", question, "sessionId", sessionId));
                SseUtil.send(emitter, "done", Map.of("rounds", 0, "maxRounds", request.maxRounds() == null ? defaultMaxRounds : request.maxRounds()));
                return;
            }
            pendingGoals.remove(goalKey);

            String route = chatClientFactory.resolveModelKey(request.model());
            boolean allowFailover = chatClientFactory.shouldFailover(request.model());
            ChatModel model = chatClientFactory.getModel(route);
            int maxRounds = request.maxRounds() != null && request.maxRounds() > 0
                    ? Math.min(request.maxRounds(), 16) : defaultMaxRounds;

            ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                    .toolCallbacks(toolRegistry.allTools())
                    .internalToolExecutionEnabled(false)
                    .build();

            List<Message> history = new ArrayList<>();
            history.add(new SystemMessage(agentSystemPrompt));
            history.add(new UserMessage(effectiveGoal));
            Prompt prompt = new Prompt(history, options);

            for (int round = 1; round <= maxRounds; round++) {
                if (!SseUtil.send(emitter, "round", Map.of("round", round, "maxRounds", maxRounds))) {
                    log.debug("客户端已断开，第 {} 轮开始前终止 Agent 循环", round);
                    return;
                }

                ChatResponse response;
                try {
                    response = model.call(prompt);
                    if (ChatClientFactory.QWEN.equals(route)) {
                        chatClientFactory.markCloudSuccess();
                    }
                } catch (Exception ex) {
                    if (allowFailover && ChatClientFactory.QWEN.equals(route)) {
                        chatClientFactory.markCloudFailure(ex);
                        route = ChatClientFactory.OLLAMA;
                        model = chatClientFactory.getModel(route);
                        allowFailover = false;
                        response = model.call(prompt);
                    } else {
                        throw ex;
                    }
                }
                if (response == null || response.getResult() == null
                        || response.getResult().getOutput() == null) {
                    throw new IllegalStateException("模型未返回有效结果");
                }
                AssistantMessage output = response.getResult().getOutput();
                String text = output.getText() == null ? "" : output.getText();

                if (response.hasToolCalls()) {
                    if (!text.isBlank()
                            && !SseUtil.send(emitter, "thought", Map.of("round", round, "content", text))) {
                        return;
                    }
                    List<Map<String, Object>> actions = new ArrayList<>();
                    for (AssistantMessage.ToolCall toolCall : output.getToolCalls()) {
                        actions.add(Map.of(
                                "name", toolCall.name(),
                                "arguments", toolCall.arguments() == null ? "" : toolCall.arguments()));
                    }
                    if (!SseUtil.send(emitter, "action", Map.of("round", round, "calls", actions))) {
                        return;
                    }
                    // 观察：手动执行工具并容错隔离，单次工具故障转为错误 Observation 喂回模型继续推理
                    List<Message> updated;
                    String observation;
                    try {
                        ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
                        updated = result.conversationHistory();
                        observation = extractLastObservation(updated);
                    } catch (Exception toolEx) {
                        log.warn("第 {} 轮工具执行异常，回填错误观察给模型继续推理: {}", round, toolEx.toString());
                        List<ToolResponseMessage.ToolResponse> errorResponses = new ArrayList<>();
                        for (AssistantMessage.ToolCall tc : output.getToolCalls()) {
                            errorResponses.add(new ToolResponseMessage.ToolResponse(
                                    tc.id(), tc.name(), "工具执行失败，请调整参数或改用其他方式获取信息。"));
                        }
                        updated = new ArrayList<>(prompt.getInstructions());
                        updated.add(output);
                        updated.add(new ToolResponseMessage(errorResponses));
                        observation = "工具调用异常，已通知智能体降级重试。";
                    }
                    if (!SseUtil.send(emitter, "observation", Map.of("round", round, "content", observation))) {
                        return;
                    }
                    prompt = new Prompt(updated, options);
                } else {
                    if (!SseUtil.send(emitter, "final", Map.of(
                            "round", round, "content", text.isBlank() ? "（模型未给出回答）" : text))) {
                        return;
                    }
                    SseUtil.send(emitter, "done", Map.of("rounds", round, "maxRounds", maxRounds));
                    return;
                }
            }

            // 达到最大轮数：去掉工具，让模型基于已有观察做最终总结
            String summary = extractTextSafely(callSummaryWithFailover(model, route, allowFailover, prompt));
            if (summary == null || summary.isBlank()) {
                summary = "已达最大执行轮数 " + maxRounds + "，未能完成完整规划，请缩小问题范围后重试。";
            }
            SseUtil.send(emitter, "final", Map.of(
                    "round", maxRounds,
                    "content", summary + "\n\n> 已达到最大执行轮数上限 " + maxRounds + "，以上为基于当前信息的总结。"));
            SseUtil.send(emitter, "done", Map.of("rounds", maxRounds, "maxRounds", maxRounds));
        } catch (Exception e) {
            log.error("Agent 执行失败", e);
            SseUtil.send(emitter, "error", "规划暂时无法完成，请稍后重试");
        } finally {
            // 无论正常结束、异常还是客户端提前断开，均保证释放 SSE 异步上下文
            SseUtil.complete(emitter);
        }
    }

    private ChatResponse callSummaryWithFailover(ChatModel model, String route, boolean allowFailover, Prompt prompt) {
        Prompt summaryPrompt = new Prompt(prompt.getInstructions());
        try {
            return model.call(summaryPrompt);
        } catch (Exception e) {
            if (allowFailover && ChatClientFactory.QWEN.equals(route)) {
                chatClientFactory.markCloudFailure(e);
                try {
                    return chatClientFactory.getModel(ChatClientFactory.OLLAMA).call(summaryPrompt);
                } catch (Exception ignored) {
                    return null;
                }
            }
            return null;
        }
    }

    private static String extractTextSafely(ChatResponse resp) {
        if (resp == null || resp.getResult() == null || resp.getResult().getOutput() == null) {
            return "";
        }
        String text = resp.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    /**
     * 需求澄清检测：识别是否缺失目的地或出行天数线索（不再仅靠长度 < 8 粗糙判定）。
     *
     * @return 缺失要素的中文描述；信息充分时返回空串
     */
    static String clarifyMissing(String goal) {
        if (goal == null || goal.isBlank()) {
            return "目的地、出行天数";
        }
        String g = goal.trim();
        boolean hasDigit = g.matches(".*\\d.*");
        boolean hasDayWord = g.matches(".*[一二三四五六七八九十两半周].*[天日周].*") || g.contains("周末");
        boolean hasPlace = !RagService.inferPlaceHint(g).isEmpty();
        if (!hasPlace && !hasDigit && !hasDayWord && g.length() < 24) {
            return "目的地、出行天数";
        }
        if (g.length() < 8 && !hasDigit && !hasDayWord) {
            return hasPlace ? "出行天数与预算偏好" : "目的地、出行天数";
        }
        return "";
    }

    /**
     * 从回填后的历史里反向找到最后一条 ToolResponseMessage，
     * 拼接其全部工具结果，生成仅用于 SSE 展示的「观察」文本。
     */
    private String extractLastObservation(List<Message> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i) instanceof ToolResponseMessage toolResponse) {
                // 一条 ToolResponseMessage 可能携带多个并行工具调用的结果，逐条换行拼接
                StringBuilder sb = new StringBuilder();
                for (ToolResponseMessage.ToolResponse resp : toolResponse.getResponses()) {
                    if (!sb.isEmpty()) {
                        sb.append("\n");
                    }
                    sb.append(resp.responseData() == null ? "" : resp.responseData());
                }
                String text = sb.toString();
                // 截断到 2000 字符：控制单个 SSE 事件的负载体积（前端渲染时还会再裁到 600 字符），
                // 防止超长工具结果阻塞写通道
                return text.length() > 2000 ? text.substring(0, 2000) + "...(已截断)" : text;
            }
        }
        // 防御性兜底：hasToolCalls 为真时历史里理论上必有 ToolResponseMessage
        return "（无工具输出）";
    }

    /**
     * 加载 Agent 系统提示词；读不到 prompts/agent-system.md 时降级为内置最小提示词，
     * 保证 Bean 创建与应用启动不被阻断（与 TripService 的 fail-fast 策略相反）。
     */
    private String loadPrompt() {
        try {
            return new ClassPathResource("prompts/agent-system.md")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "你是 ReAct 旅游规划智能体，通过思考-行动-观察循环完成任务。";
        }
    }
}
