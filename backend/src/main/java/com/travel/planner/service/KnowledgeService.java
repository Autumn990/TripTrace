package com.travel.planner.service;

import com.travel.planner.dto.KnowledgeOverviewVO;
import com.travel.planner.repository.KnowledgeRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** 知识库管理服务：校验上传文件、调用入库、列出与删除文档。 */
@Service
public class KnowledgeService {

    private static final List<String> ALLOWED_EXTENSIONS = List.of(".pdf", ".doc", ".docx", ".txt", ".md", ".markdown");

    private final IngestionService ingestionService;
    private final KnowledgeRepository knowledgeRepository;
    private final long maxFileMb;

    public KnowledgeService(IngestionService ingestionService,
                            KnowledgeRepository knowledgeRepository,
                            @Value("${travel.knowledge.max-file-mb:20}") long maxFileMb) {
        this.ingestionService = ingestionService;
        this.knowledgeRepository = knowledgeRepository;
        this.maxFileMb = maxFileMb;
    }

    public Map<String, Object> upload(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        String sourceName = IngestionService.sanitizeSourceName(file.getOriginalFilename());
        String lower = sourceName.toLowerCase();
        boolean allowed = ALLOWED_EXTENSIONS.stream().anyMatch(lower::endsWith);
        if (!allowed) {
            throw new IllegalArgumentException("仅支持 PDF / DOC / DOCX / TXT / MD 格式的攻略文档");
        }
        long maxBytes = maxFileMb * 1024L * 1024L;
        if (file.getSize() > maxBytes) {
            throw new IllegalArgumentException("文件超过大小上限 " + maxFileMb + " MB");
        }
        ByteArrayResource resource = new ByteArrayResource(file.getBytes()) {
            @Override
            public String getFilename() {
                return sourceName;
            }
        };
        int chunks = ingestionService.ingest(resource, sourceName);
        return Map.of("file", sourceName, "chunks", chunks);
    }

    public KnowledgeOverviewVO overview() {
        List<KnowledgeOverviewVO.DocumentSummary> docs = knowledgeRepository.listDocuments();
        long total = docs.stream().mapToLong(KnowledgeOverviewVO.DocumentSummary::chunks).sum();
        return new KnowledgeOverviewVO(total, docs);
    }

    public List<KnowledgeOverviewVO.DocumentSummary> listDocuments() {
        return knowledgeRepository.listDocuments();
    }

    public long totalChunks() {
        return knowledgeRepository.totalChunks();
    }

    public int deleteDocument(String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("文档来源名称不能为空");
        }
        return knowledgeRepository.deleteBySource(source.trim());
    }
}
