package com.travel.planner.controller;

import com.travel.planner.dto.ChatRequest;
import com.travel.planner.dto.ConversationSummaryVO;
import com.travel.planner.dto.PageResponse;
import com.travel.planner.service.ChatService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * 多轮对话接口（SSE 流式）。
 * <p>
 * 请求链路位置：前端聊天窗口的发送动作调用本类（app.js 的 sendChat），
 * “新对话”重置调用 clear。流式生成委托 {@link ChatService}，其内部经
 * ChatClientFactory 选择双模型（Qwen / Ollama）、按开关接入 PGVector RAG
 * 检索与工具调用，多轮上下文保存在内存 ChatMemory 中。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;
    private final ExecutorService sseExecutor;

    /**
     * 注入对话服务与 SSE 专用线程池。
     *
     * @param chatService 流式对话与历史读写服务
     * @param sseExecutor 名为 sseExecutor 的线程池，承接模型流式输出任务，
     *                    避免阻塞容器请求线程
     */
    public ChatController(ChatService chatService,
                          @Qualifier("sseExecutor") ExecutorService sseExecutor) {
        this.chatService = chatService;
        this.sseExecutor = sseExecutor;
    }

    /**
     * 发送一轮对话，模型回复以 SSE 事件流逐字回推。
     * <p>
     * POST /api/chat/stream：请求体包含会话 ID、用户消息、模型选择及 useRag/useTools 开关。
     * 事件流结构：token（增量文本片段，多次推送）→ done（收尾统计
     * conversationId/model/length，随后连接结束）；失败时推送 error（错误文本字符串）后结束。
     *
     * @param request 对话请求；先经 @Valid 校验，校验失败抛出
     *                MethodArgumentNotValidException，不进入本方法，
     *                由 GlobalExceptionHandler 统一兜底
     * @return SSE 发射器，浏览器以 text/event-stream 持续接收 token 片段
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@Valid @RequestBody ChatRequest request) {
        // 在同步请求线程捕获登录用户名并先做会话属主校验：
        // 越权访问他人已落库会话时直接返回 403，不建立 SSE 连接、不触发模型调用
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        String username = (auth != null && auth.isAuthenticated()
                && !"anonymousUser".equals(auth.getPrincipal())) ? auth.getName() : null;
        chatService.assertConversationAccess(request.conversationId(), username);

        SseEmitter emitter = new SseEmitter(300_000L); // 5 分钟超时
        // 超时或连接出错时主动 complete，释放 Servlet 异步上下文，防止 Emitter 悬挂泄漏
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> emitter.complete());
        // 模型流式生成慢且时长不可预知，必须异步执行：emitter 先立即返回给容器挂起连接，
        // ChatService 在 sseExecutor 后台线程中边收模型 token 边向 emitter 写入事件
        CompletableFuture.runAsync(() -> chatService.streamChat(request, emitter, username), sseExecutor);
        return emitter;
    }

    /** 兼容旧接口：查询指定会话的历史消息；同时支持标准路径 /conversations/{id}/messages。 */
    @GetMapping({"/history/{conversationId}", "/conversations/{conversationId}/messages"})
    public List<Map<String, String>> history(@PathVariable String conversationId) {
        return chatService.history(conversationId);
    }

    /** 面向前端重构的分页会话摘要列表（含标题、最近消息预览与更新时间）。 */
    @GetMapping("/conversations")
    public PageResponse<ConversationSummaryVO> conversations(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return chatService.listConversationSummaries(page, size);
    }

    /** 删除整个会话及其历史消息。 */
    @DeleteMapping("/conversations/{conversationId}")
    public Map<String, Object> deleteConversation(@PathVariable String conversationId) {
        boolean deleted = chatService.deleteConversation(conversationId);
        return Map.of("deleted", deleted);
    }

    /** 我的会话 ID 列表（兼容旧接口）。 */
    @GetMapping("/mine")
    public List<String> mine() {
        return chatService.myConversations();
    }

    /**
     * 清空指定会话的对话历史。
     * <p>
     * DELETE /api/chat/history/{conversationId}：前端“新对话”重置时调用，
     * 清掉内存中该会话的多轮上下文，使下一次对话从零开始。
     *
     * @param conversationId 会话 ID
     * @return {"cleared": true}，仅表示操作已完成
     */
    @DeleteMapping("/history/{conversationId}")
    public Map<String, Object> clear(@PathVariable String conversationId) {
        chatService.clearHistory(conversationId);
        return Map.of("cleared", true);
    }
}
