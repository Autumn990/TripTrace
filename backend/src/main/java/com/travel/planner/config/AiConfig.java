package com.travel.planner.config;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * AI 装配：
 * - 统一接入 Qwen（DashScope OpenAI 兼容端点）与 Ollama 两类模型，Embedding 按配置选择提供方；
 * - 对话记忆使用滑动窗口（保留最近 N 条消息）。
 * <p>
 * 请求链路位置：primaryEmbeddingModel → PgVector 自动装配构建 PGVectorStore →
 * IngestionService（知识库写入）/ RagService（检索增强）；chatMemory → ChatClientFactory 的
 * MessageChatMemoryAdvisor 与 ChatService，为多轮对话提供历史上下文。
 */
@Configuration
public class AiConfig {

    /**
     * 指定主 EmbeddingModel（openai=DashScope text-embedding-v3 / ollama=nomic-embed-text），
     * 供 PGVectorStore 等组件无歧义注入。
     * <p>
     * Spring AI 会同时自动装配两个 EmbeddingModel，用 @Primary 消除注入歧义；
     * 两个候选都以 ObjectProvider 延迟获取，只实例化被选中的一方，避免未启用对应 starter
     * 或本地 Ollama 未就绪时应用启动即失败。
     *
     * @param openAiEmbeddingModel DashScope（Qwen OpenAI 兼容端点）的嵌入模型，对应 text-embedding-v3（1024 维）
     * @param ollamaEmbeddingModel 本地 Ollama 的嵌入模型，对应 nomic-embed-text（768 维）
     * @param provider             提供方开关，读 travel.embedding.provider；默认 openai：中文语义质量更好、
     *                             且不依赖本地模型常驻，适合开箱即用
     * @return 当前生效的 EmbeddingModel，被 PgVectorStore 自动配置采用，最终服务于 IngestionService / RagService
     */
    @Bean
    @Primary
    public EmbeddingModel primaryEmbeddingModel(
            ObjectProvider<OpenAiEmbeddingModel> openAiEmbeddingModel,
            ObjectProvider<OllamaEmbeddingModel> ollamaEmbeddingModel,
            @Value("${travel.embedding.provider:openai}") String provider) {
        // 仅显式配置 ollama（忽略大小写）才切换；其余任意值（含拼写错误）都回落到 openai，保证默认链路可用。
        // 注意：两个模型输出维度不同，切换后需同步修改 application.yml 的 VECTOR_DIM 并重建向量表。
        if ("ollama".equalsIgnoreCase(provider)) {
            return ollamaEmbeddingModel.getObject();
        }
        return openAiEmbeddingModel.getObject();
    }

    /**
     * 消息窗口记忆：自动裁剪，只保留最近 window-size 条消息，防止上下文无限膨胀。
     * <p>
     * 注入 ChatClientFactory（构建 MessageChatMemoryAdvisor 挂到 ChatClient 上）与 ChatService；
     * 多会话以 ChatMemory.CONVERSATION_ID 分桶隔离，同一 conversationId 共享一个窗口。
     *
     * @param windowSize 窗口保留的最大消息条数（用户与助手消息各计 1 条），读 travel.chat.window-size；
     *                   默认 20 ≈ 最近 10 轮问答，在跨轮上下文完整性与 prompt token 成本之间折中
     * @return 滑动窗口 ChatMemory（默认内存存储，重启后历史丢失，仅适合当前单机/开发场景）
     */
    @Bean
    public ChatMemory chatMemory(@Value("${travel.chat.window-size:20}") int windowSize) {
        return MessageWindowChatMemory.builder()
                .maxMessages(windowSize)
                .build();
    }
}
