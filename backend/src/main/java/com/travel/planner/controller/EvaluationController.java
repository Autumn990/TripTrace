package com.travel.planner.controller;

import com.travel.planner.service.EvaluationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 阶段四：双模型评测接口（离线运行，供毕设量化与回归）。 */
@RestController
@RequestMapping("/api/eval")
public class EvaluationController {

    private final EvaluationService evaluationService;

    public EvaluationController(EvaluationService evaluationService) {
        this.evaluationService = evaluationService;
    }

    /** 跑一轮评测（对指定模型，默认 ollama；qwen 需配置 QWEN_API_KEY）。 */
    @PostMapping("/run")
    public List<Map<String, Object>> run(@RequestParam(defaultValue = "ollama") String model) {
        return evaluationService.run(model);
    }

    /** 历史汇总（按模型）。 */
    @GetMapping("/summary")
    public List<Map<String, Object>> summary() {
        return evaluationService.summary();
    }
}
