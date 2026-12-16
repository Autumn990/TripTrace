package com.travel.planner.tools;

import com.travel.planner.service.RagService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 攻略知识库检索工具（LLM Tool Calling），供 Agent / 对话主动检索本地 RAG 知识。
 * <p>
 * 为 Agent 提供本地 RAG 检索能力：当问题涉及已入库的攻略文档（行程模板、景点攻略等）时，
 * 经向量相似度搜索召回原文片段，补足模型自身知识的盲区。底层是 PGVector 向量库
 * （RagService 封装），topK 与相似度阈值由 travel.rag.* 配置（默认 4 条 / 0.5）。
 * <p>
 * 本类实例由 ToolRegistry 收集为 ToolCallback，供 AgentService 的 ReAct 循环与 ChatService 对话链路使用。
 */
@Component
public class KnowledgeTools {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeTools.class);

    // 向量库检索封装；search() 本身不吞异常，故障兜底由本类的 try/catch 负责
    private final RagService ragService;

    public KnowledgeTools(RagService ragService) {
        this.ragService = ragService;
    }

    /**
     * 攻略知识库检索：真调 PGVector 相似度搜索，返回 topK 个最相关片段拼接的文本。
     * <p>
     * 与包内其他 @Tool 方法一致：向量库故障时降级为文本提示而非抛异常，
     * 避免 KnowledgeTools 成为唯一会中断整个 Agent 循环的工具（B6）。异常原文只进日志。
     *
     * @param query 自然语言检索问题，如「北京 故宫 预约」
     * @return 每个片段按「【来源】+ 正文」组织、片段间空行分隔；无命中或检索失败时返回固定提示语
     */
    @Tool(name = "search_travel_guide", description = "检索本地旅游攻略知识库（已入库的攻略文档），返回与查询最相关的攻略片段。如查询'北京 故宫 预约'")
    public String searchTravelGuide(@ToolParam(description = "检索问题，如：北京三日游行程安排") String query) {
        try {
            // topK / 相似度阈值在 RagService 构造时从 travel.rag.* 读入，这里无需再传
            List<org.springframework.ai.document.Document> docs = ragService.search(query);
            if (docs.isEmpty()) {
                return "知识库中未找到相关攻略内容。";
            }
            StringBuilder sb = new StringBuilder();
            for (var doc : docs) {
                String source = String.valueOf(doc.getMetadata().getOrDefault("source", "未知来源"));
                String text = doc.getText() == null ? "" : doc.getText();
                // 单片段截到 800 字符：配合 AgentService 对整段 observation 的 2000 字符上限，
                // 避免一条长攻略挤掉同轮其他工具的观察内容
                if (text.length() > 800) {
                    text = text.substring(0, 800) + "...";
                }
                sb.append("【").append(source).append("】\n").append(text).append("\n\n");
            }
            return sb.toString().trim();
        } catch (Exception e) {
            // 与其余工具策略一致：故障降级为文本观察，异常原文只进日志，不泄露给用户/Agent
            log.warn("攻略知识库检索工具执行失败: {}", e.toString());
            return "知识库暂不可用，请稍后再试或改用其他方式。";
        }
    }
}
