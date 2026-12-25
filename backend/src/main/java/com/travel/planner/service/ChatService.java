package com.travel.planner.service;

import com.travel.planner.dto.ChatRequest;
import com.travel.planner.dto.ConversationSummaryVO;
import com.travel.planner.dto.PageResponse;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.ConversationRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.tools.ToolRegistry;
import com.travel.planner.tools.WebSearchTools;
import com.travel.planner.util.SseUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 多轮对话服务：
 * - 滑动窗口对话记忆（仅存纯净用户问答，不混入膨胀 RAG 上下文，防止跨轮污染与复读循环）
 * - RAG（RagService 严格按向量匹配度与目的地过滤检索，并经 .system(...) 注入当轮上下文）
 * - 知识库未命中时，自动结合 WebSearchTools 联网搜索补充目的地信息，交由大模型规划
 * - 实时循环输出断路器（检测重复片段/重复行后立即截断流式输出并清理尾缀）
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final ChatClientFactory chatClientFactory;
    private final ChatMemory chatMemory;
    private final RagService ragService;
    private final ToolRegistry toolRegistry;
    private final WebSearchTools webSearchTools;
    private final ConversationRepository conversationRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;

    public ChatService(ChatClientFactory chatClientFactory,
                       ChatMemory chatMemory,
                       RagService ragService,
                       ToolRegistry toolRegistry,
                       WebSearchTools webSearchTools,
                       ConversationRepository conversationRepository,
                       CurrentUser currentUser,
                       AuthService authService) {
        this.chatClientFactory = chatClientFactory;
        this.chatMemory = chatMemory;
        this.ragService = ragService;
        this.toolRegistry = toolRegistry;
        this.webSearchTools = webSearchTools;
        this.conversationRepository = conversationRepository;
        this.currentUser = currentUser;
        this.authService = authService;
    }

    /**
     * 校验当前调用方是否有权访问指定会话，返回已登录用户的 userId（游客返回 null）。
     * 若会话已落库且不属于当前用户（含未登录访问已落库会话），抛出 ForbiddenException。
     */
    public Long assertConversationAccess(String conversationId, String authUsername) {
        Long currentUid = (authUsername != null && !authUsername.isBlank())
                ? authService.userId(authUsername)
                : null;
        java.util.Optional<Long> owner = conversationRepository.ownerOf(conversationId);
        if (owner.isPresent()) {
            if (currentUid == null || !owner.get().equals(currentUid)) {
                throw new com.travel.planner.security.ForbiddenException("无权访问该会话");
            }
        }
        return currentUid;
    }

    /** 构造按用户隔离的内存 ChatMemory 键，防止不同用户或游客与登录用户之间串话。 */
    static String memoryKey(String conversationId, Long userId) {
        return userId == null ? "g:" + conversationId : "u:" + userId + ":" + conversationId;
    }

    /**
     * 流式对话：token 增量通过 SSE 事件 token 推送，结束推送 done。
     */
    public void streamChat(ChatRequest request, SseEmitter emitter, String authUsername) {
        final String rawMessage = request.message();
        final java.util.Optional<String> loggedUser = java.util.Optional.ofNullable(authUsername)
                .filter(s -> !s.isBlank());
        final Long currentUid;
        try {
            currentUid = assertConversationAccess(request.conversationId(), loggedUser.orElse(null));
        } catch (com.travel.planner.security.ForbiddenException e) {
            SseUtil.send(emitter, "error", "无权访问该会话");
            SseUtil.complete(emitter);
            return;
        }
        final String memKey = memoryKey(request.conversationId(), currentUid);

        if (currentUid != null) {
            // 服务重启后内存 ChatMemory 为空：先从数据库回灌历史窗口，防止模型“失忆”
            hydrateMemoryIfEmpty(request.conversationId(), memKey);
            try {
                conversationRepository.ensure(request.conversationId(), currentUid);
                conversationRepository.append(request.conversationId(), "user", rawMessage);
            } catch (Exception e) {
                log.warn("对话用户消息落库失败: {}", e.toString());
            }
        }

        try {
            if (!SseUtil.send(emitter, "meta", Map.of("conversationId", request.conversationId()))) {
                SseUtil.complete(emitter);
                return;
            }
            String ragContext = request.useRag()
                    ? ragService.retrieveContext(rawMessage, 600)
                    : "";

            String turnSystemPrompt = buildTurnSystemPrompt(rawMessage, ragContext, request.useTools());
            String primaryRoute = chatClientFactory.resolveModelKey(request.model());
            boolean allowFailover = chatClientFactory.shouldFailover(request.model());
            streamWithRoute(primaryRoute, rawMessage, turnSystemPrompt, request, memKey, emitter, loggedUser, allowFailover);
        } catch (Exception e) {
            log.error("对话处理失败", e);
            SseUtil.send(emitter, "error", "对话暂时无法完成，请稍后重试");
            SseUtil.complete(emitter);
        }
    }

    /** 服务重启或冷会话首次续聊时，从数据库回灌最近对话历史到内存 ChatMemory。 */
    void hydrateMemoryIfEmpty(String conversationId, String memKey) {
        try {
            List<Message> existing = chatMemory.get(memKey);
            if (existing != null && !existing.isEmpty()) {
                return;
            }
            List<Map<String, String>> recent = conversationRepository.recentMessages(conversationId, 18);
            if (recent == null || recent.isEmpty()) {
                return;
            }
            List<Message> restored = new ArrayList<>(recent.size());
            for (Map<String, String> row : recent) {
                String role = row.get("role");
                String content = row.get("content");
                if (content == null || content.isBlank()) {
                    continue;
                }
                if ("user".equals(role)) {
                    restored.add(new UserMessage(content));
                } else if ("assistant".equals(role)) {
                    restored.add(new AssistantMessage(content));
                }
            }
            if (!restored.isEmpty()) {
                chatMemory.add(memKey, restored);
            }
        } catch (Exception e) {
            log.debug("回灌历史对话到内存失败，已跳过: {}", e.getMessage());
        }
    }

    private String buildTurnSystemPrompt(String rawMessage, String ragContext, boolean useTools) {
        String base = chatClientFactory.getSystemPrompt();
        if (!ragContext.isBlank()) {
            return base + "\n\n## 本轮知识库参考资料（已按向量匹配度检索）\n" + ragContext
                    + "\n\n重要要求：请紧扣用户当前需求结合上述参考资料给出唯一一套精炼方案，可在末尾简短注明参考文件名；"
                    + "只回答一次，写完总结即直接结束，不要生成第二套方案或套用无关城市。";
        }
        if (useTools && rawMessage != null && rawMessage.trim().length() >= 2 && webSearchTools != null) {
            String webContext = webSearchTools.searchSummary(rawMessage);
            if (!webContext.isBlank()) {
                return base + "\n\n## 联网搜索补充信息（知识库未匹配到相关内容，已根据用户问题自动搜索）\n" + webContext
                        + "\n\n重要要求：本地知识库未收录该目的地，请结合以上搜索结果与你的旅游知识直接给出唯一一套经典路线建议（包含建议城市、核心景点、美食、交通与预算参考），"
                        + "写到结尾附带1句询问是否需要微调天数或预算即直接结束，不要额外生成第二套方案或套用其他城市。";
            }
        }
        return base + "\n\n## 本轮检索提示\n"
                + "本地知识库暂未匹配到与本问题直接相关的攻略。请结合搜索工具或自身旅游知识紧扣用户需求直接给出唯一一套路线规划建议（结尾询问可细化偏好即直接结束），"
                + "不要额外输出重复内容或套用无关城市攻略。";
    }

    private void streamWithRoute(String route, String rawMessage, String turnSystemPrompt, ChatRequest request,
                                 String memKey, SseEmitter emitter, java.util.Optional<String> loggedUser,
                                 boolean allowFailover) {
        ChatClient client = chatClientFactory.getClient(route);
        var spec = client.prompt()
                .system(turnSystemPrompt)
                .user(rawMessage)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, memKey));
        if (request.useTools()) {
            spec.toolCallbacks(toolRegistry.allTools());
        }

        StringBuilder full = new StringBuilder();
        AtomicBoolean loopAborted = new AtomicBoolean(false);
        AtomicBoolean clientDisconnected = new AtomicBoolean(false);
        try {
            spec.stream().chatResponse()
                    .takeWhile(cr -> !loopAborted.get() && !clientDisconnected.get())
                    .doOnNext(cr -> {
                        if (loopAborted.get() || clientDisconnected.get()) {
                            return;
                        }
                        if (cr.getResult() != null && cr.getResult().getOutput() != null
                                && cr.getResult().getOutput().getText() != null) {
                            String token = cr.getResult().getOutput().getText();
                            if (token.isEmpty()) {
                                return;
                            }
                            full.append(token);
                            int cutAt = detectLoopStopLength(full);
                            if (cutAt >= 0) {
                                loopAborted.set(true);
                                full.setLength(cutAt);
                                log.warn("检测到模型循环输出，已自动截断重复内容 (保留 {} 字符)", cutAt);
                                return;
                            }
                            if (!SseUtil.send(emitter, "token", token)) {
                                clientDisconnected.set(true);
                                log.debug("客户端已断开，提前终止对话流式输出");
                            }
                        }
                    })
                    .doOnComplete(() -> {
                        String finalText = full.toString().trim();
                        if (loopAborted.get()) {
                            sanitizeLastMemoryTurn(memKey, finalText);
                        }
                        if (ChatClientFactory.QWEN.equals(route) && !finalText.isEmpty()) {
                            chatClientFactory.markCloudSuccess();
                        }
                        if (loggedUser.isPresent() && !finalText.isEmpty()) {
                            try {
                                conversationRepository.append(request.conversationId(), "assistant", finalText);
                            } catch (Exception e) {
                                log.warn("对话助手消息落库失败: {}", e.toString());
                            }
                        }
                        if (!clientDisconnected.get()) {
                            SseUtil.send(emitter, "done", Map.of(
                                    "conversationId", request.conversationId(),
                                    "model", route,
                                    "length", finalText.length()));
                        }
                        SseUtil.complete(emitter);
                    })
                    .blockLast();
        } catch (Exception e) {
            if (allowFailover && ChatClientFactory.QWEN.equals(route) && full.isEmpty() && !clientDisconnected.get()) {
                chatClientFactory.markCloudFailure(e);
                removeTrailingOrphanUserMessage(memKey, rawMessage);
                streamWithRoute(ChatClientFactory.OLLAMA, rawMessage, turnSystemPrompt, request, memKey, emitter, loggedUser, false);
                return;
            }
            throw e;
        }
    }

    /** 云端首轮失败切本地 Ollama 前，移除 MessageChatMemoryAdvisor 已写入的孤儿用户消息，避免上下文重复。 */
    private void removeTrailingOrphanUserMessage(String memKey, String rawMessage) {
        try {
            List<Message> existing = chatMemory.get(memKey);
            if (existing == null || existing.isEmpty()) {
                return;
            }
            Message last = existing.get(existing.size() - 1);
            if (last instanceof UserMessage && rawMessage != null && rawMessage.equals(last.getText())) {
                List<Message> trimmed = new ArrayList<>(existing.subList(0, existing.size() - 1));
                chatMemory.clear(memKey);
                if (!trimmed.isEmpty()) {
                    chatMemory.add(memKey, trimmed);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 若因触发防循环截断，同步清理内存滑窗里最后一条助手机器人消息，防止污染下一轮。 */
    private void sanitizeLastMemoryTurn(String conversationId, String cleanText) {
        try {
            List<Message> existing = chatMemory.get(conversationId);
            if (existing == null || existing.isEmpty()) {
                return;
            }
            List<Message> updated = new ArrayList<>(existing);
            for (int i = updated.size() - 1; i >= 0; i--) {
                if (updated.get(i) instanceof AssistantMessage) {
                    if (cleanText.isBlank()) {
                        updated.remove(i);
                    } else {
                        updated.set(i, new AssistantMessage(cleanText));
                    }
                    break;
                }
            }
            chatMemory.clear(conversationId);
            chatMemory.add(conversationId, updated);
        } catch (Exception ignored) {
            // 内存清理失败不影响主响应收尾
        }
    }

    /**
     * 实时重复循环检测：
     * 1) 非空且长度>=16字符的整行出现 >=3 次（模型复读清单/来源标题）
     * 2) 相邻整行（>=8字符）连续重复 3 次
     * 3) 末尾连续重复 3 次相同字符块（块长 28~140）
     * 命中时返回干净前缀截断位置；未命中返回 -1。
     */
    public static int detectLoopStopLength(CharSequence seq) {
        if (seq == null || seq.length() < 90) {
            return -1;
        }
        int totalLen = seq.length();
        int maxWindow = 4000;
        int windowStart = Math.max(0, totalLen - maxWindow);
        String text = seq.subSequence(windowStart, totalLen).toString();
        int len = text.length();

        // 1 & 2) 按行检测重复（仅扫描末尾有界窗口，避免长输出 O(N^2)）
        Map<String, Integer> lineCounts = new HashMap<>();
        String prevTrimmed = "";
        int consecutive = 0;
        int idx = 0;
        while (idx < len) {
            int nl = text.indexOf('\n', idx);
            if (nl < 0) {
                // 尚未换行的最后半行留给块检测，不做完整行计数
                break;
            }
            String line = text.substring(idx, nl).trim();
            if (!line.isEmpty() && !line.matches("^[-=*#]{3,}$")) {
                if (line.equals(prevTrimmed) && line.length() >= 8) {
                    consecutive++;
                    if (consecutive >= 3) {
                        return windowStart + idx;
                    }
                } else {
                    prevTrimmed = line;
                    consecutive = 1;
                }
                if (line.length() >= 16) {
                    int cnt = lineCounts.merge(line, 1, Integer::sum);
                    if (cnt >= 3) {
                        return windowStart + idx;
                    }
                }
            }
            idx = nl + 1;
        }

        // 3) 连续字符块尾缀三连重复（例如 ---【来源...】---【来源...】---【来源...】）
        int maxUnit = Math.min(140, len / 3);
        for (int unitLen = 28; unitLen <= maxUnit; unitLen++) {
            int p3 = len - unitLen;
            int p2 = p3 - unitLen;
            int p1 = p2 - unitLen;
            if (text.regionMatches(p1, text, p2, unitLen) && text.regionMatches(p2, text, p3, unitLen)) {
                return windowStart + p2;
            }
        }
        return -1;
    }

    /**
     * 读取对话历史（滑动窗口内的消息）。
     */
    public List<Map<String, String>> history(String conversationId) {
        Long uid = assertConversationAccess(conversationId, currentUser.username().orElse(null));
        if (conversationRepository.ownerOf(conversationId).isPresent()) {
            return conversationRepository.history(conversationId);
        }
        String memKey = memoryKey(conversationId, uid);
        List<Map<String, String>> list = new ArrayList<>();
        for (var message : chatMemory.get(memKey)) {
            String role = switch (message.getMessageType()) {
                case USER -> "user";
                case ASSISTANT -> "assistant";
                case SYSTEM -> "system";
                case TOOL -> "tool";
            };
            if ("tool".equals(role) || "system".equals(role)) {
                continue;
            }
            String text = message.getText();
            if (text != null && !text.isBlank()) {
                list.add(Map.of("role", role, "content", text));
            }
        }
        return list;
    }

    /** 我的会话 ID 列表（兼容旧接口）。 */
    public List<String> myConversations() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return conversationRepository.listIdsByOwner(authService.userId(u));
    }

    /** 分页会话摘要列表（面向前端重构的标准接口）。 */
    public PageResponse<ConversationSummaryVO> listConversationSummaries(int page, int size) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        long uid = authService.userId(u);
        int safePage = PageResponse.normalizePage(page);
        int safeSize = PageResponse.normalizeSize(size, 20, 100);
        long total = conversationRepository.countByOwner(uid);
        List<ConversationSummaryVO> items = conversationRepository.listSummariesByOwner(uid, safePage, safeSize);
        return PageResponse.of(items, safePage, safeSize, total);
    }

    /** 清空指定会话的对话记忆。 */
    public void clearHistory(String conversationId) {
        Long uid = assertConversationAccess(conversationId, currentUser.username().orElse(null));
        if (uid != null && conversationRepository.ownerOf(conversationId).isPresent()) {
            conversationRepository.clearOwned(conversationId, uid);
        }
        chatMemory.clear(memoryKey(conversationId, uid));
    }

    /** 删除整个会话及其全部历史消息。 */
    public boolean deleteConversation(String conversationId) {
        Long uid = assertConversationAccess(conversationId, currentUser.username().orElse(null));
        boolean deleted = false;
        if (uid != null && conversationRepository.ownerOf(conversationId).isPresent()) {
            deleted = conversationRepository.deleteOwned(conversationId, uid);
        }
        chatMemory.clear(memoryKey(conversationId, uid));
        return deleted;
    }
}
