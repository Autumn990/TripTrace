package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * 多轮对话请求（SSE 流式）。
 *
 * <p>前端发往 {@code POST /api/chat/stream} 的请求体，经 {@code @Valid} 校验：
 * 仅 {@code message} 必填，其余字段可省略。
 */
public record ChatRequest(
        /** 会话 ID：对话记忆的分区键；省略时由服务端自动生成唯一 ID，禁止共享公共默认会话。 */
        @Size(max = 64, message = "会话 ID 长度不能超过 64 个字符") String conversationId,
        /** 本轮用户消息内容，必填，不允许为空白；流式回复完成后写入对话记忆。 */
        @NotBlank(message = "消息不能为空") @Size(max = 4000, message = "单次消息长度不能超过 4000 字") String message,
        /** 模型选择：仅 ollama 会切到本地模型，其余（含兜底）走 auto/qwen。 */
        String model,        // qwen | ollama，按请求切换
        /** 是否启用攻略知识库（RAG）检索并把命中切片注入上下文；基本类型，前端 JSON 省略该字段时按 false 处理。 */
        boolean useRag,      // 是否启用攻略知识库检索
        /** 是否启用工具调用（天气、地理编码、票价及 MCP 地图工具）；基本类型，省略时按 false 处理。 */
        boolean useTools     // 是否启用工具调用（天气/地理/票价/MCP）
) {
    public ChatRequest {
        if (conversationId == null || conversationId.isBlank()) {
            conversationId = "conv-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        } else {
            conversationId = conversationId.trim();
        }
        model = (model == null || model.isBlank()) ? "auto" : model.toLowerCase();
    }
}
