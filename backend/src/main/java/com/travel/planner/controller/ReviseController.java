package com.travel.planner.controller;

import com.travel.planner.dto.ReviseRequest;
import com.travel.planner.service.ReviseService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 对话式修改行程与版本管理接口（同时支持 /api/trips/{id}/** 与兼容旧路径 /api/trip/mine/{id}/**）。 */
@RestController
public class ReviseController {

    private final ReviseService reviseService;

    public ReviseController(ReviseService reviseService) {
        this.reviseService = reviseService;
    }

    /** 生成修改建议（pending，不覆盖正式行程），返回结构化 diff 摘要。 */
    @PostMapping({"/api/trips/{id}/revise", "/api/trip/mine/{id}/revise"})
    public ReviseService.ReviseResult revise(@PathVariable String id, @Valid @RequestBody ReviseRequest body) throws Exception {
        return reviseService.revise(id, body.instruction().trim(), body.model());
    }

    /** 确认应用某版本。 */
    @PostMapping({"/api/trips/{id}/revisions/{version}/apply", "/api/trip/mine/{id}/apply/{version}"})
    public Map<String, Object> apply(@PathVariable String id, @PathVariable int version) {
        return Map.of("applied", reviseService.apply(id, version));
    }

    /** 回滚到某版本。 */
    @PostMapping({"/api/trips/{id}/revisions/{version}/rollback", "/api/trip/mine/{id}/rollback/{version}"})
    public Map<String, Object> rollback(@PathVariable String id, @PathVariable int version) {
        return Map.of("rolledBack", reviseService.rollback(id, version));
    }

    /** 版本列表。 */
    @GetMapping({"/api/trips/{id}/revisions", "/api/trip/mine/{id}/versions"})
    public List<Map<String, Object>> versions(@PathVariable String id) {
        return reviseService.versions(id);
    }
}
