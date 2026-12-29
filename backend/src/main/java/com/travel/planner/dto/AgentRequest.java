package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * ReAct 规划 Agent 请求（SSE 流式）。
 *
 * <p>前端发往 {@code POST /api/agent/stream} 的请求体，经 {@code @Valid} 校验：
 * 仅 {@code goal} 必填，其余为选填项。支持携带 {@code sessionId} 续接多轮需求澄清。
 */
public record AgentRequest(
        /** 规划目标：一句自然语言旅行任务（如“帮我规划杭州三日亲子游”），必填，不允许为空白。 */
        @NotBlank(message = "规划目标不能为空") @Size(max = 4000, message = "规划目标长度不能超过 4000 字") String goal,
        /** 模型标识：qwen（DashScope 在线）或 ollama（本地）；null/空白由紧凑构造器兜底为 qwen 并统一转小写。 */
        String model,
        /** ReAct 最大推理轮数；null 或 ≤0 时使用服务端配置 travel.agent.max-rounds（默认 8），超过 16 会被截断为 16。 */
        Integer maxRounds,
        /** 可选会话 ID：用于多轮需求澄清时自动拼接上一轮目标与本轮补充信息。 */
        String sessionId
) {
    public AgentRequest {
        model = (model == null || model.isBlank()) ? "auto" : model.toLowerCase();
    }

    public AgentRequest(String goal, String model, Integer maxRounds) {
        this(goal, model, maxRounds, null);
    }
}
