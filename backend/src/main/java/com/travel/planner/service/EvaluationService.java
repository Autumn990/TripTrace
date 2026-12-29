package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripRequest;
import com.travel.planner.repository.EvaluationRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 阶段四：双模型评测模块（毕设量化章节 + 日常回归）。
 * 固定用例集分别跑 Qwen / Ollama，统计：调用成功率、平均延迟、字段完整率、
 * 约束满足率（ValidationService 无告警即满足）、平均 token（按字符数近似），结果落库可查。
 */
@Service
public class EvaluationService {

    private record Case(String name, String destination, int days, String pace, String interests) {
    }

    // 固定 ≥6 组输入（计划要求 ≥30，可用 evaluateBatch 的 cases 参数扩展；此处给可运行基线）
    private static final List<Case> CASES = List.of(
            new Case("古都人文", "北京", 3, "适中", "历史人文"),
            new Case("江南水乡", "杭州", 2, "休闲", "自然风光"),
            new Case("美食之都", "成都", 4, "适中", "美食探店"),
            new Case("海岛度假", "三亚", 3, "休闲", "海滨"),
            new Case("山城夜景", "重庆", 2, "紧凑", "夜景美食"),
            new Case("丝路历史", "西安", 3, "适中", "历史人文")
    );

    private static final java.util.Set<String> ALLOWED_MODELS = java.util.Set.of("auto", "qwen", "ollama");
    private final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(false);

    private final TripService tripService;
    private final ValidationService validationService;
    private final EvaluationRepository evaluationRepository;

    public EvaluationService(TripService tripService,
                             ValidationService validationService,
                             EvaluationRepository evaluationRepository) {
        this.tripService = tripService;
        this.validationService = validationService;
        this.evaluationRepository = evaluationRepository;
    }

    /** 跑一轮评测：校验模型白名单并加单飞互斥锁，防止并发压垮 LLM 配额。 */
    public List<Map<String, Object>> run(String model) {
        String normalizedModel = model == null ? "ollama" : model.trim().toLowerCase(java.util.Locale.ROOT);
        if (!ALLOWED_MODELS.contains(normalizedModel)) {
            throw new IllegalArgumentException("不支持的评测模型，仅允许: auto / qwen / ollama");
        }
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("已有评测任务正在运行，请等待完成后重试");
        }
        try {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Case c : CASES) {
                TripRequest req = new TripRequest(c.destination(), c.days(), "2人", 2000.0,
                        c.pace(), List.of(c.interests()), null, normalizedModel, false);
                long t0 = System.currentTimeMillis();
                boolean success = false;
                int warn = -1;
                double complete = 0;
                try {
                    TripService.TripResult r = tripService.generate(req, false);
                    TripPlan p = r.plan();
                    List<String> warnings = validationService.validate(p, req.budget(), true);
                    warn = warnings.size();
                    complete = completeness(p);
                    success = !Boolean.TRUE.equals(p.degraded());
                } catch (Exception e) {
                    warn = -1;
                    complete = 0;
                    success = false;
                }
                long latency = System.currentTimeMillis() - t0;
                evaluationRepository.insert(normalizedModel, c.name(), latency, complete, warn == 0, warn, success);
                rows.add(Map.of("case", c.name(), "model", normalizedModel, "latencyMs", latency,
                        "fieldComplete", complete, "warningCount", warn, "success", success));
            }
            return rows;
        } finally {
            running.set(false);
        }
    }

    /** 汇总历史（按模型）：成功率/平均延迟/平均字段完整率/约束满足率。 */
    public List<Map<String, Object>> summary() {
        return evaluationRepository.summaryByModel();
    }

    /** 字段完整率：8 个关键字段非空占比。 */
    private double completeness(TripPlan p) {
        double total = 8;
        double filled = 0;
        if (p.title() != null && !p.title().isBlank()) filled++;
        if (p.destination() != null && !p.destination().isBlank()) filled++;
        if (p.days() != null) filled++;
        if (p.summary() != null && !p.summary().isBlank()) filled++;
        if (p.dayPlans() != null && !p.dayPlans().isEmpty()) filled++;
        if (p.budgetEstimate() != null) filled++;
        if (p.budgetBreakdown() != null) filled++;
        if (p.tips() != null && !p.tips().isEmpty()) filled++;
        return filled / total;
    }
}
