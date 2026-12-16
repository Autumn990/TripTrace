package com.travel.planner.service;

import com.travel.planner.repository.KnowledgeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 攻略文档接入服务：Tika 解析（PDF/DOCX/MD/TXT）→ Token 切片 → 向量化入库（PGVector）。
 *
 * <p>依赖的组件：Spring AI 的 TikaDocumentReader（Apache Tika 统一解析各类文档格式，PDF 底层走 PDFBox、
 * HTML 走 jsoup，本类无需分别对接这些解析器）、TokenTextSplitter（按 embedding 模型的 token 数切片）、
 * VectorStore（PGVector 实现：add 时先经 EmbeddingModel 把每个切片向量化，再批量写入向量表）。
 * <p>Embedding 服务由 application.yml 配置（OpenAI text-embedding-v3 或本地 Ollama nomic-embed-text），
 * 向量维度必须与 pgvector 建表维度（${VECTOR_DIM}）一致，否则写入报错。
 */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final VectorStore vectorStore;
    private final KnowledgeRepository knowledgeRepository;
    private final boolean seedDocs;

    public IngestionService(VectorStore vectorStore, boolean seedDocs) {
        this(vectorStore, null, seedDocs);
    }

    @Autowired
    public IngestionService(VectorStore vectorStore,
                            ObjectProvider<KnowledgeRepository> knowledgeRepositoryProvider,
                            @Value("${travel.rag.seed-docs:true}") boolean seedDocs) {
        this.vectorStore = vectorStore;
        this.knowledgeRepository = knowledgeRepositoryProvider == null ? null : knowledgeRepositoryProvider.getIfAvailable();
        this.seedDocs = seedDocs;
    }

    public int ingest(Resource resource, String sourceName) {
        String safeSource = sanitizeSourceName(sourceName);
        TikaDocumentReader reader = new TikaDocumentReader(resource);
        List<Document> docs = reader.get();
        String detectedCity = detectCity(safeSource, docs);
        // 先按整篇文档打来源与城市标签；切片时 metadata 会被继承，支持检索侧按城市过滤。
        docs.forEach(doc -> {
            doc.getMetadata().put("source", safeSource);
            if (!detectedCity.isEmpty()) {
                doc.getMetadata().put("city", detectedCity);
            }
        });

        // 默认参数：每块约 800 token（对齐 embedding 模型的上下文窗口），优先在标点/句子边界切分；
        // 块与块之间没有 overlap 重叠，需要重叠语义时要改用带参构造。过短、无法有效嵌入的尾块会被丢弃。
        TokenTextSplitter splitter = new TokenTextSplitter();
        List<Document> chunks = splitter.apply(docs);

        if (!chunks.isEmpty()) {
            // 重导幂等化：使用类型安全的 FilterExpressionBuilder 构造等值过滤，杜绝文件名拼接引起的表达式注入
            try {
                vectorStore.delete(new FilterExpressionBuilder().eq("source", safeSource).build());
            } catch (Exception e) {
                log.warn("清理来源 [{}] 的旧切片失败，继续按稳定 id 覆盖导入: {}", safeSource, e.getMessage());
            }
            // 切片改写为确定性 id（来源名+序号的 name-based UUID）：PGVector 写入按 id upsert，
            // 稳定 id 使同内容重导为覆盖而非累积
            List<Document> stableChunks = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                Document chunk = chunks.get(i);
                stableChunks.add(Document.builder()
                        .id(UUID.nameUUIDFromBytes(
                                (safeSource + "#" + i).getBytes(StandardCharsets.UTF_8)).toString())
                        .text(chunk.getText())
                        .metadata(chunk.getMetadata())
                        .build());
            }
            vectorStore.add(stableChunks);
        }
        log.info("文档 [{}] 入库完成: 原始 {} 片段 -> 切片 {} 块", safeSource, docs.size(), chunks.size());
        return chunks.size();
    }

    /** 清洗文档来源名：剥离路径分隔符与控制字符，防止目录穿越与特殊字符污染元数据。 */
    public static String sanitizeSourceName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "upload";
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) {
            return "upload";
        }
        return name.length() > 128 ? name.substring(0, 128) : name;
    }

    /**
     * 启动后自动导入内置种子攻略（classpath:docs/seed/*）。
     *
     * <p>挂在 ApplicationReadyEvent 上，等数据源、VectorStore、embedding 客户端全部就绪再执行；
     * 任何失败只记日志，不阻塞应用启动。切片采用稳定 id 并按来源先删后插（见 ingest），
     * 重复导入为覆盖、不再累积重复行；但每次启动仍会重新嵌入消耗 embedding 配额，
     * 种子不常变的环境仍可用 travel.rag.seed-docs=false 关闭。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void seedBuiltInDocs() {
        if (!seedDocs) {
            return;
        }
        try {
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            Resource[] resources = resolver.getResources("classpath:docs/seed/*");
            int total = 0;
            int skipped = 0;
            for (Resource resource : resources) {
                String name = sanitizeSourceName(resource.getFilename() == null ? "seed" : resource.getFilename());
                if (knowledgeRepository != null && knowledgeRepository.existsBySource(name)) {
                    skipped++;
                    continue;
                }
                try {
                    total += ingest(resource, name);
                } catch (Exception e) {
                    log.warn("种子文档 [{}] 导入失败: {}", name, e.getMessage());
                }
            }
            log.info("内置攻略种子检查完成：新导入 {} 个切片，跳过已入库文档 {} 篇", total, skipped);
        } catch (Exception e) {
            // 整体兜底：数据库或 embedding 服务不可用时放弃种子导入，不影响应用其余功能启动。
            log.warn("种子攻略导入失败（可检查 Embedding 服务与数据库）: {}", e.getMessage());
        }
    }

    /** 从文件名或正文前 200 字自动识别所属城市（复用 RagService 统一词典）。 */
    private String detectCity(String sourceName, List<Document> docs) {
        String name = sourceName == null ? "" : sourceName;
        for (String city : RagService.KNOWN_CITIES) {
            if (name.contains(city)) {
                return city;
            }
        }
        String sample = docs.isEmpty() || docs.get(0).getText() == null ? ""
                : docs.get(0).getText().substring(0, Math.min(200, docs.get(0).getText().length()));
        for (String city : RagService.KNOWN_CITIES) {
            if (sample.contains(city)) {
                return city;
            }
        }
        return "";
    }
}
