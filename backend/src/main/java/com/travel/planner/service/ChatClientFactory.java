package com.travel.planner.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.function.Function;

/**
 * 多模型统一接入与冗余路由工厂：
 * - 首选云端 Qwen（DashScope OpenAI 兼容端点）
 * - 云端未配置、断网、欠费或接口异常时，自动降级切换至本地 Ollama，保障服务高可用
 * - 支持显式指定模型键（如评测模块对比测试 qwen vs ollama）
 */
@Component
public class ChatClientFactory {

    private static final Logger log = LoggerFactory.getLogger(ChatClientFactory.class);

    public static final String AUTO = "auto";
    public static final String QWEN = "qwen";
    public static final String OLLAMA = "ollama";

    private final ChatModel qwenChatModel;
    private final ChatModel ollamaChatModel;
    private final ChatMemory chatMemory;
    private final String systemPrompt;
    private final String qwenApiKey;
    private final String primaryProvider;
    private final boolean fallbackEnabled;
    private final long cooldownMs;

    private volatile long lastCloudFailureMs = 0L;

    public ChatClientFactory(@Qualifier("openAiChatModel") ChatModel qwenChatModel,
                             @Qualifier("ollamaChatModel") ChatModel ollamaChatModel,
                             ChatMemory chatMemory,
                             @Value("${spring.ai.openai.api-key:}") String qwenApiKey,
                             @Value("${travel.ai.primary:qwen}") String primaryProvider,
                             @Value("${travel.ai.fallback-enabled:true}") boolean fallbackEnabled,
                             @Value("${travel.ai.cooldown-ms:60000}") long cooldownMs) {
        this.qwenChatModel = qwenChatModel;
        this.ollamaChatModel = ollamaChatModel;
        this.chatMemory = chatMemory;
        this.qwenApiKey = qwenApiKey;
        this.primaryProvider = primaryProvider;
        this.fallbackEnabled = fallbackEnabled;
        this.cooldownMs = Math.max(0L, cooldownMs);
        this.systemPrompt = loadPrompt();
    }

    /** 云端 API Key 是否已配置有效值（非空且非占位符）。 */
    public boolean isCloudConfigured() {
        return qwenApiKey != null && !qwenApiKey.isBlank()
                && !"sk-placeholder".equalsIgnoreCase(qwenApiKey.trim());
    }

    /** 云端当前是否处于可用状态（已配置且未处于故障冷却期）。 */
    public boolean isCloudHealthy() {
        if (!isCloudConfigured()) {
            return false;
        }
        long failAt = lastCloudFailureMs;
        return failAt == 0L || (System.currentTimeMillis() - failAt) >= cooldownMs;
    }

    /** 标记云端模型调用失败，进入冷却期，后续请求直接切到本地冗余模型。 */
    public void markCloudFailure(Throwable cause) {
        lastCloudFailureMs = System.currentTimeMillis();
        log.warn("云端模型异常，已触发本地模型冗余切换（冷却 {} ms）: {}", cooldownMs,
                cause == null ? "unknown" : cause.getMessage());
    }

    /** 标记云端调用成功，清除故障冷却状态。 */
    public void markCloudSuccess() {
        if (lastCloudFailureMs != 0L) {
            lastCloudFailureMs = 0L;
            log.info("云端模型调用恢复正常");
        }
    }

    /** 当前默认路由到的活跃模型名称（供状态接口观测）。 */
    public String currentActiveModel() {
        return resolveModelKey(AUTO);
    }

    /**
     * 解析实际使用的模型键：
     * - 显式传入 "ollama" 或 "qwen" 时严格按指定模型执行（用于双模型对比评测）
     * - 传入 null / 空白 / "auto" 时按服务端配置与健康状态自动路由（云端优先，异常降级本地）
     */
    public String resolveModelKey(String requestedKey) {
        if (OLLAMA.equalsIgnoreCase(requestedKey)) {
            return OLLAMA;
        }
        if (QWEN.equalsIgnoreCase(requestedKey)) {
            return QWEN;
        }
        if (OLLAMA.equalsIgnoreCase(primaryProvider)) {
            return OLLAMA;
        }
        if (isCloudHealthy() || !fallbackEnabled) {
            return QWEN;
        }
        return OLLAMA;
    }

    /** 该请求是否允许在云端失败时自动切换到本地模型。 */
    public boolean shouldFailover(String requestedKey) {
        return fallbackEnabled
                && (requestedKey == null || requestedKey.isBlank() || AUTO.equalsIgnoreCase(requestedKey));
    }

    /** 按解析后的路由键获取 ChatModel。 */
    public ChatModel getModel(String modelKey) {
        String resolved = resolveModelKey(modelKey);
        return OLLAMA.equals(resolved) ? ollamaChatModel : qwenChatModel;
    }

    /** 构建无记忆的 ChatClient（专供单次结构化生成、修订、格式修复等任务，防止写入共享 default 记忆桶导致跨用户泄漏）。 */
    public ChatClient getStatelessClient(String modelKey) {
        ChatModel model = getModel(modelKey);
        return ChatClient.builder(model)
                .defaultSystem(systemPrompt)
                .build();
    }

    /** 按精确路由键构建 ChatClient（带系统提示词与滑动窗口记忆，调用方必须传入按用户隔离的 CONVERSATION_ID）。 */
    public ChatClient getClient(String modelKey) {
        ChatModel model = getModel(modelKey);
        return ChatClient.builder(model)
                .defaultSystem(systemPrompt)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();
    }

    /**
     * 同步调用容灾封装：使用无记忆客户端，自动模式下云端调用异常/空响应时自动切换本地 Ollama 重试。
     */
    public String callWithFailover(String requestedKey, Function<ChatClient, String> action) {
        String route = resolveModelKey(requestedKey);
        try {
            String res = action.apply(getStatelessClient(route));
            if (res == null || res.isBlank()) {
                throw new IllegalStateException("模型返回空内容");
            }
            if (QWEN.equals(route)) {
                markCloudSuccess();
            }
            return res;
        } catch (Exception ex) {
            if (QWEN.equals(route) && shouldFailover(requestedKey)) {
                markCloudFailure(ex);
                return action.apply(getStatelessClient(OLLAMA));
            }
            throw ex;
        }
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    private String loadPrompt() {
        try {
            ClassPathResource resource = new ClassPathResource("prompts/system.md");
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "你是一位专业的中文旅游规划助手。";
        }
    }
}
