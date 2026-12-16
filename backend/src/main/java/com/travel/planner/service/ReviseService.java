package com.travel.planner.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 对话式修改行程服务：
 * - 外置 Prompt 模板，保留原始预算/日期/兴趣约束；
 * - JSON 解析失败自动重试 1 次格式修复，仍失败则明确抛错，不再静默写入未变更的脏版本；
 * - 事务 + 行级排他锁保障版本号严格递增，支持应用与回滚。
 */
@Service
public class ReviseService {

    private final ChatClientFactory chatClientFactory;
    private final TripRepository tripRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;
    private final TripDiffService diffService;
    private final ValidationService validationService;
    private final TransactionTemplate txTemplate;
    private final ObjectMapper mapper;
    private final String revisePromptTemplate;

    public record ReviseResult(int pendingVersion, TripPlan plan, TripDiffService.Diff diff) {
    }

    public ReviseService(ChatClientFactory chatClientFactory, TripRepository tripRepository,
                         CurrentUser currentUser, AuthService authService,
                         TripDiffService diffService, ValidationService validationService) {
        this(chatClientFactory, tripRepository, currentUser, authService, diffService, validationService,
                (TransactionTemplate) null, new ObjectMapper());
    }

    @Autowired
    public ReviseService(ChatClientFactory chatClientFactory, TripRepository tripRepository,
                         CurrentUser currentUser, AuthService authService,
                         TripDiffService diffService, ValidationService validationService,
                         ObjectProvider<PlatformTransactionManager> txManagerProvider,
                         ObjectMapper mapper) {
        this(chatClientFactory, tripRepository, currentUser, authService, diffService, validationService,
                resolveTxTemplate(txManagerProvider), mapper);
    }

    private ReviseService(ChatClientFactory chatClientFactory, TripRepository tripRepository,
                          CurrentUser currentUser, AuthService authService,
                          TripDiffService diffService, ValidationService validationService,
                          TransactionTemplate txTemplate, ObjectMapper mapper) {
        this.chatClientFactory = chatClientFactory;
        this.tripRepository = tripRepository;
        this.currentUser = currentUser;
        this.authService = authService;
        this.diffService = diffService;
        this.validationService = validationService;
        this.txTemplate = txTemplate;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.revisePromptTemplate = loadPromptTemplate();
    }

    private static TransactionTemplate resolveTxTemplate(ObjectProvider<PlatformTransactionManager> provider) {
        PlatformTransactionManager tm = provider == null ? null : provider.getIfAvailable();
        return tm == null ? null : new TransactionTemplate(tm);
    }

    /** 生成修改建议（pending，不覆盖正式行程；模型调用在事务外，写版本在短事务内加行锁防并发覆盖）。 */
    public ReviseResult revise(String tripId, String instruction, String model) throws Exception {
        long uid = requireUserId();
        TripPlan current = findOwnedOrThrow(tripId, uid);
        String json = mapper.writeValueAsString(current);
        String prompt = revisePromptTemplate
                .replace("{{instruction}}", instruction)
                .replace("{{tripJson}}", json);

        String out = chatClientFactory.callWithFailover(model,
                client -> client.prompt().user(prompt).call().content());
        TripPlan revised = parseStrict(out);
        if (revised == null) {
            // 解析失败自动做 1 次格式修复，仍失败则明确报错，杜绝静默返回原行程的假成功
            String repairPrompt = "你刚才的输出不是合法的 JSON 对象，请仅输出修复后的合法行程 JSON，不要包含任何解释或 Markdown 标记：\n\n" + out;
            String repaired = chatClientFactory.callWithFailover(model,
                    client -> client.prompt().user(repairPrompt).call().content());
            revised = parseStrict(repaired);
            if (revised == null) {
                throw new IllegalStateException("AI 返回的行程修改结果格式异常，请稍后重试");
            }
        }

        // 继承原有约束元数据（预算上限、出发日期、节奏、兴趣）并补齐 itemId 与坐标
        TripPlan merged = revised.withConstraints(
                current.startDate(), current.budgetLimit(), current.budgetPerPerson(),
                current.pace(), current.interests());
        merged = TripService.ensureItemIds(merged);
        if (validationService != null) {
            merged = validationService.enrichCoordinatesAndDuration(merged);
        }
        boolean perPerson = merged.budgetPerPerson() == null || merged.budgetPerPerson();
        List<String> warnings = validationService == null
                ? List.of()
                : validationService.validate(merged, merged.budgetLimit(), perPerson);
        TripPlan finalRevised = merged.withWarnings(warnings);

        TripDiffService.Diff diff = diffService.diff(current, finalRevised);
        int version = inTransaction(() -> {
            tripRepository.lockOwnedForUpdate(tripId, uid)
                    .orElseThrow(() -> new ForbiddenException("无权访问该行程"));
            int nextVersion = tripRepository.maxVersion(tripId) + 1;
            tripRepository.saveRevision(tripId, nextVersion, finalRevised, "pending: " + instruction);
            return nextVersion;
        });
        return new ReviseResult(version, finalRevised, diff);
    }

    /** 确认应用某版本到正式行程（事务 + 行级排他锁保证主表更新与版本记录原子一致）。 */
    @Transactional
    public boolean apply(String tripId, int version) {
        return applyWithNote(tripId, version, "applied from v" + version);
    }

    /** 回滚到指定版本（事务 + 行级排他锁）。 */
    @Transactional
    public boolean rollback(String tripId, int version) {
        return applyWithNote(tripId, version, "rolled back to v" + version);
    }

    private boolean applyWithNote(String tripId, int version, String note) {
        long uid = requireUserId();
        return inTransaction(() -> {
            tripRepository.lockOwnedForUpdate(tripId, uid)
                    .orElseThrow(() -> notFoundOrForbidden(tripId));
            TripPlan plan = tripRepository.revision(tripId, version)
                    .orElseThrow(() -> new ResourceNotFoundException("指定的行程版本不存在"));
            tripRepository.applyRevision(tripId, plan);
            int nextVersion = tripRepository.maxVersion(tripId) + 1;
            tripRepository.saveRevision(tripId, nextVersion, plan, note);
            return true;
        });
    }

    public List<Map<String, Object>> versions(String tripId) {
        findOwnedOrThrow(tripId, requireUserId());
        return tripRepository.revisions(tripId);
    }

    private long requireUserId() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(u);
    }

    private TripPlan findOwnedOrThrow(String tripId, long uid) {
        return tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> notFoundOrForbidden(tripId));
    }

    private RuntimeException notFoundOrForbidden(String tripId) {
        return tripRepository.existsById(tripId)
                ? new ForbiddenException("无权访问该行程")
                : new ResourceNotFoundException("行程不存在");
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (txTemplate == null) {
            return action.get();
        }
        return txTemplate.execute(status -> action.get());
    }

    private TripPlan parseStrict(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String cleaned = content.trim().replaceAll("^```(json)?\\s*", "").replaceAll("```\\s*$", "");
        int s = cleaned.indexOf('{');
        int e = cleaned.lastIndexOf('}');
        if (s >= 0 && e > s) {
            try {
                TripPlan parsed = mapper.readValue(cleaned.substring(s, e + 1), TripPlan.class);
                if (parsed.dayPlans() != null && !parsed.dayPlans().isEmpty()) {
                    return parsed;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private String loadPromptTemplate() {
        try {
            return new ClassPathResource("prompts/trip-revise.md").getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "你是行程编辑助手。下面是现有行程 JSON 和用户的修改指令。请只输出修改后的完整 JSON（结构不变），"
                    + "不要输出任何解释或 Markdown 标记。\n\n指令：{{instruction}}\n\n现有行程：\n{{tripJson}}";
        }
    }
}
