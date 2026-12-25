package com.travel.planner.controller;

import com.travel.planner.dto.KnowledgeOverviewVO;
import com.travel.planner.service.KnowledgeService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/** 攻略知识库接口（严格委托 KnowledgeService，Controller 不再直连 JdbcTemplate）。 */
@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    private final KnowledgeService knowledgeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.planner.service.AdminAuditService auditService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.planner.security.CurrentUser currentUser;

    public KnowledgeController(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) throws Exception {
        Map<String, Object> res = knowledgeService.upload(file);
        if (auditService != null) {
            String admin = currentUser != null ? currentUser.username().orElse("admin") : "admin";
            auditService.record(admin, "KB_UPLOAD", "KNOWLEDGE",
                    file == null ? "" : String.valueOf(file.getOriginalFilename()), null, res);
        }
        return res;
    }

    /** 合并文档清单与总切片数的标准概览契约。 */
    @GetMapping("/overview")
    public KnowledgeOverviewVO overview() {
        return knowledgeService.overview();
    }

    @GetMapping("/documents")
    public List<KnowledgeOverviewVO.DocumentSummary> documents() {
        return knowledgeService.listDocuments();
    }

    @DeleteMapping("/documents")
    public Map<String, Object> deleteDocument(@RequestParam("source") String source) {
        int n = knowledgeService.deleteDocument(source);
        if (auditService != null) {
            String admin = currentUser != null ? currentUser.username().orElse("admin") : "admin";
            auditService.record(admin, "KB_DELETE", "KNOWLEDGE", source, null, Map.of("chunks", n));
        }
        return Map.of("deleted", true, "chunks", n);
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return Map.of("chunks", knowledgeService.totalChunks());
    }
}
