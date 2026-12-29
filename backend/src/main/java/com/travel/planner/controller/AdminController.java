package com.travel.planner.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.DestinationDetailVO;
import com.travel.planner.dto.DestinationHotVO;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import com.travel.planner.service.DestinationService;
import com.travel.planner.service.KnowledgeService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 管理员后台接口：RBAC 校验 + 运营总览 + 热门推荐运营 + 社区治理 + 用户台账。 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private static final Pattern SAFE_COVER_LOCAL = Pattern.compile("^img/[a-zA-Z0-9._/-]+$");
    private static final Pattern SAFE_COVER_HTTP = Pattern.compile("^https?://[^\\s<>\"']+$", Pattern.CASE_INSENSITIVE);

    private final JdbcTemplate jdbc;
    private final CurrentUser currentUser;
    private final UserRepository userRepository;
    private final DestinationService destinationService;
    private final KnowledgeService knowledgeService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private AuthService authService;

    @Autowired(required = false)
    private com.travel.planner.service.AdminAuditService auditService;

    @Autowired(required = false)
    private com.travel.planner.service.ContentReportService reportService;

    @Autowired(required = false)
    private com.travel.planner.service.ContentModerationService moderationService;

    @org.springframework.beans.factory.annotation.Value("${travel.admin.bootstrap-password:}")
    private String bootstrapPassword = "";

    public AdminController(
            JdbcTemplate jdbc,
            CurrentUser currentUser,
            UserRepository userRepository,
            DestinationService destinationService,
            KnowledgeService knowledgeService,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.userRepository = userRepository;
        this.destinationService = destinationService;
        this.knowledgeService = knowledgeService;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void initAdminAndDestinations() {
        try {
            if (bootstrapPassword != null && !bootstrapPassword.isBlank()
                    && userRepository.findByUsername("admin").isEmpty()) {
                jdbc.update(
                        "INSERT INTO app_user (username, password_hash, role, nickname) VALUES (?, ?, 'ADMIN', '系统管理员') ON CONFLICT (username) DO NOTHING",
                        "admin", new BCryptPasswordEncoder().encode(bootstrapPassword)
                );
            }
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM destinations", Integer.class);
            if (count != null && count == 0) {
                for (DestinationHotVO hot : destinationService.listHotDestinations()) {
                    DestinationDetailVO detail = destinationService.getCityDetail(hot.cityCode());
                    String json = objectMapper.writeValueAsString(detail);
                    jdbc.update(
                            "INSERT INTO destinations (city_code, name, region, tag, card_days, subtitle, cover_url, recommended_days, budget_per_person, detail_json, heat_score, is_pinned, is_active) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, FALSE, TRUE) ON CONFLICT (city_code) DO NOTHING",
                            hot.cityCode(), hot.name(), hot.region(),
                            hot.tag() == null || hot.tag().isBlank() ? "热门城市" : hot.tag(),
                            hot.days() > 0 ? hot.days() : 3,
                            hot.subtitle(), hot.coverUrl(),
                            hot.recommendedDays(), hot.budgetPerPerson(), json, 100
                    );
                }
            }
        } catch (Exception ignored) {
            // 首次迁移未执行时容错
        }
    }

    private void requireAdmin() {
        String username = currentUser.username().orElseThrow(() -> new ForbiddenException("请先登录管理员账号"));
        AppUser user = userRepository.findByUsername(username).orElseThrow(() -> new ForbiddenException("用户不存在"));
        if (!"ADMIN".equalsIgnoreCase(user.role())) {
            throw new ForbiddenException("仅管理员可执行此操作");
        }
    }

    private int safeCount(String sql) {
        try {
            Integer v = jdbc.queryForObject(sql, Integer.class);
            return v == null ? 0 : v;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 运营总览 KPI 与热门城市 Top 5。 */
    @GetMapping("/overview")
    public Map<String, Object> overview() {
        requireAdmin();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("userCount", safeCount("SELECT COUNT(*) FROM app_user"));
        res.put("tripCount", safeCount("SELECT COUNT(*) FROM trip"));
        res.put("postCount", safeCount("SELECT COUNT(*) FROM travel_post"));
        res.put("commentCount", safeCount("SELECT COUNT(*) FROM travel_post_comment"));
        res.put("favoriteCount", safeCount("SELECT COUNT(*) FROM favorite_place"));
        res.put("activeDestinationCount", safeCount("SELECT COUNT(*) FROM destinations WHERE is_active = TRUE"));
        res.put("totalDestinationCount", safeCount("SELECT COUNT(*) FROM destinations"));
        try {
            var ko = knowledgeService.overview();
            res.put("knowledgeChunks", ko.totalChunks());
            res.put("knowledgeDocs", ko.documents() == null ? 0 : ko.documents().size());
        } catch (Exception e) {
            res.put("knowledgeChunks", 0);
            res.put("knowledgeDocs", 0);
        }
        res.put("topDestinations", jdbc.queryForList(
                "SELECT city_code AS \"cityCode\", name, region, heat_score AS \"heatScore\", is_pinned AS \"isPinned\", is_active AS \"isActive\" FROM destinations ORDER BY is_pinned DESC, heat_score DESC, name ASC LIMIT 5"
        ));
        return res;
    }

    /** 热门目的地列表（含已下架）。 */
    @GetMapping("/destinations")
    public List<Map<String, Object>> listDestinations() {
        requireAdmin();
        return jdbc.queryForList(
                "SELECT city_code AS \"cityCode\", name, region, COALESCE(NULLIF(tag, ''), '热门城市') AS tag, COALESCE(card_days, 3) AS \"cardDays\", subtitle, cover_url AS \"coverUrl\", recommended_days AS \"recommendedDays\", budget_per_person AS \"budgetPerPerson\", heat_score AS \"heatScore\", is_pinned AS \"isPinned\", is_active AS \"isActive\" FROM destinations ORDER BY is_pinned DESC, heat_score DESC, name ASC"
        );
    }

    /** 新增热门目的地。 */
    @PostMapping("/destinations")
    public Map<String, Object> createDestination(@RequestBody Map<String, Object> body) {
        requireAdmin();
        String cityCode = String.valueOf(body.getOrDefault("cityCode", "")).trim().toLowerCase().replaceAll("[^a-z0-9_-]", "");
        String name = String.valueOf(body.getOrDefault("name", "")).trim();
        if (cityCode.isEmpty() || name.isEmpty()) {
            throw new IllegalArgumentException("城市代码和城市名称不能为空");
        }
        String region = String.valueOf(body.getOrDefault("region", "国内")).trim();
        if (region.isEmpty()) region = "国内";
        String tag = String.valueOf(body.getOrDefault("tag", "自然风光")).trim();
        if (tag.isEmpty()) tag = "热门城市";
        String subtitle = String.valueOf(body.getOrDefault("subtitle", name + "热门城市漫游推荐")).trim();
        String coverUrl = sanitizeCoverUrl(String.valueOf(body.getOrDefault("coverUrl", "img/banner-hero.jpg")).trim());
        String recommendedDays = String.valueOf(body.getOrDefault("recommendedDays", "3-4天")).trim();
        int cardDays = 3;
        try {
            if (body.get("cardDays") != null) {
                cardDays = Math.max(1, Math.min(15, Integer.parseInt(String.valueOf(body.get("cardDays")))));
            }
        } catch (NumberFormatException ignored) {
        }
        int budget = 2000;
        try {
            if (body.get("budgetPerPerson") != null) {
                budget = Math.max(100, Integer.parseInt(String.valueOf(body.get("budgetPerPerson"))));
            }
        } catch (NumberFormatException ignored) {
        }
        DestinationDetailVO detail = new DestinationDetailVO(
                cityCode, name, name + " · 精选旅行灵感", subtitle, tag, coverUrl,
                "四季皆宜", recommendedDays, budget, List.of(), List.of()
        );
        try {
            String json = objectMapper.writeValueAsString(detail);
            jdbc.update(
                    "INSERT INTO destinations (city_code, name, region, tag, card_days, subtitle, cover_url, recommended_days, budget_per_person, detail_json, heat_score, is_pinned, is_active) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 80, FALSE, TRUE) " +
                    "ON CONFLICT (city_code) DO UPDATE SET name = EXCLUDED.name, region = EXCLUDED.region, tag = EXCLUDED.tag, card_days = EXCLUDED.card_days, subtitle = EXCLUDED.subtitle, cover_url = EXCLUDED.cover_url, recommended_days = EXCLUDED.recommended_days, budget_per_person = EXCLUDED.budget_per_person, detail_json = EXCLUDED.detail_json, updated_at = NOW()",
                    cityCode, name, region, tag, cardDays, subtitle, coverUrl, recommendedDays, budget, json
            );
            recordAudit("DEST_UPSERT", "DESTINATION", cityCode, null, Map.of("name", name, "region", region));
            return Map.of("ok", true, "cityCode", cityCode, "name", name);
        } catch (Exception e) {
            throw new IllegalStateException("保存城市失败，请检查参数后重试");
        }
    }

    /** 编辑 / 置顶 / 上下架热门目的地（同步更新 detail_json）。 */
    @PatchMapping("/destinations/{cityCode}")
    public Map<String, Object> updateDestination(@PathVariable String cityCode, @RequestBody Map<String, Object> body) {
        requireAdmin();
        if (body.containsKey("isPinned")) {
            jdbc.update("UPDATE destinations SET is_pinned = ?, updated_at = NOW() WHERE city_code = ?",
                    Boolean.TRUE.equals(body.get("isPinned")), cityCode);
        }
        if (body.containsKey("isActive")) {
            jdbc.update("UPDATE destinations SET is_active = ?, updated_at = NOW() WHERE city_code = ?",
                    Boolean.TRUE.equals(body.get("isActive")), cityCode);
        }
        String nextSubtitle = null;
        if (body.containsKey("subtitle") && body.get("subtitle") != null) {
            nextSubtitle = String.valueOf(body.get("subtitle")).trim();
            jdbc.update("UPDATE destinations SET subtitle = ?, updated_at = NOW() WHERE city_code = ?",
                    nextSubtitle, cityCode);
        }
        String nextTag = null;
        if (body.containsKey("tag") && body.get("tag") != null) {
            nextTag = String.valueOf(body.get("tag")).trim();
            if (!nextTag.isEmpty()) {
                jdbc.update("UPDATE destinations SET tag = ?, updated_at = NOW() WHERE city_code = ?",
                        nextTag, cityCode);
            }
        }
        Integer nextBudget = null;
        if (body.containsKey("budgetPerPerson") && body.get("budgetPerPerson") != null) {
            try {
                nextBudget = Math.max(100, Integer.parseInt(String.valueOf(body.get("budgetPerPerson"))));
                jdbc.update("UPDATE destinations SET budget_per_person = ?, updated_at = NOW() WHERE city_code = ?",
                        nextBudget, cityCode);
            } catch (NumberFormatException ignored) {
            }
        }
        if (nextSubtitle != null || nextTag != null || nextBudget != null) {
            syncDestinationDetailJson(cityCode, nextSubtitle, nextTag, nextBudget);
        }
        recordAudit("DEST_UPDATE", "DESTINATION", cityCode, null, body);
        return Map.of("ok", true, "cityCode", cityCode);
    }

    private void syncDestinationDetailJson(String cityCode, String subtitle, String tag, Integer budget) {
        try {
            List<String> rows = jdbc.query(
                    "SELECT detail_json FROM destinations WHERE city_code = ?",
                    (rs, i) -> rs.getString("detail_json"),
                    cityCode
            );
            if (rows.isEmpty() || rows.get(0) == null) return;
            DestinationDetailVO old = objectMapper.readValue(rows.get(0), DestinationDetailVO.class);
            DestinationDetailVO updated = new DestinationDetailVO(
                    old.cityCode(), old.name(), old.headline(),
                    subtitle != null ? subtitle : old.subtitle(),
                    tag != null && !tag.isEmpty() ? tag : old.tag(),
                    old.coverUrl(), old.bestSeason(), old.recommendedDays(),
                    budget != null ? budget : old.budgetPerPerson(),
                    old.landmarks(), old.routes()
            );
            jdbc.update("UPDATE destinations SET detail_json = ? WHERE city_code = ?",
                    objectMapper.writeValueAsString(updated), cityCode);
        } catch (Exception ignored) {
        }
    }

    private static String sanitizeCoverUrl(String raw) {
        if (raw == null || raw.isBlank()) return "img/banner-hero.jpg";
        if (raw.contains("..")) throw new IllegalArgumentException("封面路径不合法");
        if (com.travel.planner.service.MediaStorageService.isSafeMediaUrl(raw)) return raw;
        if (SAFE_COVER_LOCAL.matcher(raw).matches()) return raw;
        if (SAFE_COVER_HTTP.matcher(raw).matches() && raw.length() <= 512) return raw;
        throw new IllegalArgumentException("封面图片仅支持站内图片路径或 http(s) 链接");
    }

    /** 删除热门目的地。 */
    @DeleteMapping("/destinations/{cityCode}")
    public Map<String, Object> deleteDestination(@PathVariable String cityCode) {
        requireAdmin();
        int n = jdbc.update("DELETE FROM destinations WHERE city_code = ?", cityCode);
        if (n > 0) recordAudit("DEST_DELETE", "DESTINATION", cityCode, null, Map.of());
        return Map.of("ok", n > 0, "cityCode", cityCode);
    }

    /** 手动触发刷新城市实时热度。 */
    @PostMapping("/destinations/refresh-heat")
    public Map<String, Object> refreshHeatScores() {
        requireAdmin();
        return refreshHeatInternal();
    }

    @Scheduled(cron = "0 0 * * * *")
    public void scheduledRefreshHeat() {
        refreshHeatInternal();
    }

    private Map<String, Object> refreshHeatInternal() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT city_code, name FROM destinations");
        if (rows.isEmpty()) {
            return Map.of("ok", true, "updated", 0);
        }
        // 一次性拉取三张表目的地频次并在内存中匹配累加，避免 N×3 次无索引 ILIKE 查询
        List<Map<String, Object>> tripCounts = jdbc.queryForList("SELECT destination, COUNT(*) AS cnt FROM trip WHERE destination IS NOT NULL GROUP BY destination");
        List<Map<String, Object>> postCounts = jdbc.queryForList("SELECT destination, COUNT(*) AS cnt FROM travel_post WHERE destination IS NOT NULL GROUP BY destination");
        List<Map<String, Object>> favCounts = jdbc.queryForList("SELECT COALESCE(location, '') || ' ' || COALESCE(name, '') AS text, COUNT(*) AS cnt FROM favorite_place GROUP BY location, name");
        for (Map<String, Object> row : rows) {
            String code = String.valueOf(row.get("city_code"));
            String name = String.valueOf(row.get("name")).trim().toLowerCase(java.util.Locale.ROOT);
            int trips = sumMatching(tripCounts, "destination", name);
            int posts = sumMatching(postCounts, "destination", name);
            int favs = sumMatching(favCounts, "text", name);
            int score = 50 + trips * 3 + posts * 2 + favs;
            jdbc.update("UPDATE destinations SET heat_score = ?, updated_at = NOW() WHERE city_code = ?", score, code);
        }
        return Map.of("ok", true, "updated", rows.size());
    }

    private static int sumMatching(List<Map<String, Object>> rows, String field, String needleLower) {
        if (needleLower.isEmpty()) return 0;
        int sum = 0;
        for (Map<String, Object> r : rows) {
            Object val = r.get(field);
            if (val != null && String.valueOf(val).toLowerCase(java.util.Locale.ROOT).contains(needleLower)) {
                sum += ((Number) r.get("cnt")).intValue();
            }
        }
        return sum;
    }

    /** 社区帖子治理列表。 */
    @GetMapping("/posts")
    public List<Map<String, Object>> listPosts(@RequestParam(required = false, defaultValue = "") String q) {
        requireAdmin();
        String kw = q == null ? "" : q.trim();
        List<Map<String, Object>> rows;
        if (kw.isEmpty()) {
            rows = jdbc.queryForList(
                    "SELECT p.id, p.title, p.destination, p.content, p.images::text AS \"imagesJson\", p.visibility, p.likes_count AS \"likesCount\", p.clone_count AS \"cloneCount\", p.created_at AS \"createdAt\", u.username AS \"authorUsername\", u.role AS \"authorRole\", COALESCE(u.status, 'ACTIVE') AS \"authorStatus\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\" " +
                    "FROM travel_post p JOIN app_user u ON u.id = p.author_id ORDER BY p.created_at DESC LIMIT 100"
            );
        } else {
            String like = "%" + TravelPostRepository.normalizeLike(kw) + "%";
            rows = jdbc.queryForList(
                    "SELECT p.id, p.title, p.destination, p.content, p.images::text AS \"imagesJson\", p.visibility, p.likes_count AS \"likesCount\", p.clone_count AS \"cloneCount\", p.created_at AS \"createdAt\", u.username AS \"authorUsername\", u.role AS \"authorRole\", COALESCE(u.status, 'ACTIVE') AS \"authorStatus\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\" " +
                    "FROM travel_post p JOIN app_user u ON u.id = p.author_id WHERE p.title ILIKE ? ESCAPE '\\' OR p.destination ILIKE ? ESCAPE '\\' OR u.username ILIKE ? ESCAPE '\\' ORDER BY p.created_at DESC LIMIT 100",
                    like, like, like
            );
        }
        for (Map<String, Object> row : rows) {
            Object raw = row.remove("imagesJson");
            List<String> imgs = List.of();
            if (raw != null) {
                try {
                    imgs = objectMapper.readValue(String.valueOf(raw), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
                } catch (Exception ignored) {
                }
            }
            row.put("images", imgs == null ? List.of() : imgs);
        }
        return rows;
    }

    /** 管理员隐藏帖子（转为仅作者可见 PRIVATE）。 */
    @PatchMapping("/posts/{id}/hide")
    public Map<String, Object> hidePost(@PathVariable String id) {
        requireAdmin();
        int n = jdbc.update("UPDATE travel_post SET visibility = 'PRIVATE', updated_at = NOW() WHERE id = ?", id);
        if (n > 0) recordAudit("POST_HIDE", "POST", id, null, Map.of("visibility", "PRIVATE"));
        return Map.of("ok", n > 0, "id", id, "visibility", "PRIVATE");
    }

    /** 管理员恢复帖子公开展示（转为 PUBLIC）。 */
    @PatchMapping("/posts/{id}/restore")
    public Map<String, Object> restorePost(@PathVariable String id) {
        requireAdmin();
        int n = jdbc.update("UPDATE travel_post SET visibility = 'PUBLIC', updated_at = NOW() WHERE id = ?", id);
        if (n > 0) recordAudit("POST_RESTORE", "POST", id, null, Map.of("visibility", "PUBLIC"));
        return Map.of("ok", n > 0, "id", id, "visibility", "PUBLIC");
    }

    /**
     * 只读风险扫描：按敏感词分级标记帖子与评论供人工复核，禁止在扫描过程中自动删帖/删评/封号。
     */
    @PostMapping("/ai-audit/scan")
    public Map<String, Object> aiAuditScan(@RequestBody(required = false) Map<String, Object> body) {
        requireAdmin();
        List<String> highWords = new java.util.ArrayList<>(
                moderationService != null
                        ? com.travel.planner.service.ContentModerationService.HIGH_RISK_WORDS
                        : List.of(
                                "赌博", "博彩", "网赌", "六合彩", "色情", "招嫖", "卖淫", "毒品", "冰毒", "大麻", "摇头丸",
                                "枪支", "弹药", "炸药", "管制刀具", "暴恐", "恐怖袭击", "邪教", "自杀教学", "反动",
                                "诈骗", "电信诈骗", "洗钱", "跑分", "刷单", "套现", "非法集资", "传销", "假币", "假证",
                                "代开发票", "办假证", "窃听器", "迷药", "外挂", "违禁品", "黑产", "买卖个人信息", "偷拍"
                        ));
        List<String> mediumWords = new java.util.ArrayList<>(
                moderationService != null
                        ? com.travel.planner.service.ContentModerationService.MEDIUM_RISK_WORDS
                        : List.of(
                                "加微信", "微信号", "加V", "加QQ", "私聊转账", "代购", "低价票", "内部票", "黄牛", "倒票",
                                "返现", "引流", "兼职日结", "零团费", "黑导游", "免费领", "广告", "刷好评", "水军",
                                "人肉搜索", "曝光隐私", "辱骂", "造谣"
                        ));
        if (body != null && body.get("customWords") != null) {
            String raw = String.valueOf(body.get("customWords")).trim();
            if (!raw.isEmpty()) {
                for (String w : raw.split("[,，\\s]+")) {
                    if (!w.isBlank()) highWords.add(w.trim());
                }
            }
        }
        List<Map<String, Object>> posts = jdbc.queryForList(
                "SELECT p.id, p.title, p.destination, p.content, p.images::text AS \"imagesJson\", p.visibility, u.username AS \"authorUsername\", u.role AS \"authorRole\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\", COALESCE(u.status, 'ACTIVE') AS \"authorStatus\" " +
                "FROM travel_post p JOIN app_user u ON u.id = p.author_id ORDER BY p.created_at DESC LIMIT 200"
        );
        List<Map<String, Object>> results = new java.util.ArrayList<>();
        int highCount = 0;
        int mediumCount = 0;
        int safeCount = 0;
        for (Map<String, Object> p : posts) {
            String text = (String.valueOf(p.getOrDefault("title", "")) + " " + String.valueOf(p.getOrDefault("content", ""))).toLowerCase();
            List<String> hits = new java.util.ArrayList<>();
            String level = "SAFE";
            for (String w : highWords) {
                if (text.contains(w.toLowerCase())) {
                    hits.add(w);
                    level = "HIGH";
                }
            }
            for (String w : mediumWords) {
                if (text.contains(w.toLowerCase())) {
                    hits.add(w);
                    if (!"HIGH".equals(level)) level = "MEDIUM";
                }
            }
            String postId = String.valueOf(p.get("id"));
            String visibility = String.valueOf(p.get("visibility"));
            String authorUsername = String.valueOf(p.getOrDefault("authorUsername", ""));
            String authorRole = String.valueOf(p.getOrDefault("authorRole", "USER"));
            String authorStatus = String.valueOf(p.getOrDefault("authorStatus", "ACTIVE"));
            String suggestion;

            if ("HIGH".equals(level)) {
                highCount++;
                suggestion = "命中高风险敏感词，请人工核实语境（如是否为防骗科普）后决定隐藏、下架或封禁作者";
            } else if ("MEDIUM".equals(level)) {
                mediumCount++;
                suggestion = "疑似营销导流或争议词，建议人工复核后按需隐藏";
            } else {
                safeCount++;
                suggestion = "内容正常，未检出违规敏感词";
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", postId);
            item.put("title", p.get("title"));
            item.put("destination", p.get("destination"));
            item.put("content", p.get("content"));
            item.put("visibility", visibility);
            item.put("authorName", p.get("authorName"));
            item.put("authorUsername", authorUsername);
            item.put("authorRole", authorRole);
            item.put("authorStatus", authorStatus);
            item.put("riskLevel", level);
            item.put("hitWords", hits);
            item.put("suggestion", suggestion);
            List<String> imgs = List.of();
            Object rawImgs = p.get("imagesJson");
            if (rawImgs != null) {
                try {
                    imgs = objectMapper.readValue(String.valueOf(rawImgs), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
                } catch (Exception ignored) {
                }
            }
            item.put("images", imgs == null ? List.of() : imgs);
            results.add(item);
        }
        results.sort((a, b) -> Integer.compare(riskRank(String.valueOf(b.get("riskLevel"))), riskRank(String.valueOf(a.get("riskLevel")))));

        // 同步只读扫描评论区，标记命中敏感词的评论供人工复核
        List<Map<String, Object>> flaggedComments = new java.util.ArrayList<>();
        List<Map<String, Object>> comments = jdbc.queryForList(
                "SELECT c.id, c.post_id AS \"postId\", p.title AS \"postTitle\", c.content, u.username AS \"authorUsername\", u.role AS \"authorRole\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\" " +
                "FROM travel_post_comment c JOIN travel_post p ON p.id = c.post_id JOIN app_user u ON u.id = c.author_id ORDER BY c.created_at DESC LIMIT 300"
        );
        for (Map<String, Object> c : comments) {
            String cText = String.valueOf(c.getOrDefault("content", "")).toLowerCase();
            List<String> cHits = new java.util.ArrayList<>();
            String cLevel = "SAFE";
            for (String w : highWords) {
                if (cText.contains(w.toLowerCase())) {
                    cHits.add(w);
                    cLevel = "HIGH";
                }
            }
            for (String w : mediumWords) {
                if (cText.contains(w.toLowerCase())) {
                    cHits.add(w);
                    if (!"HIGH".equals(cLevel)) cLevel = "MEDIUM";
                }
            }
            if (!"SAFE".equals(cLevel)) {
                Map<String, Object> flagged = new LinkedHashMap<>(c);
                flagged.put("riskLevel", cLevel);
                flagged.put("hitWords", cHits);
                flaggedComments.add(flagged);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", posts.size());
        out.put("highCount", highCount);
        out.put("mediumCount", mediumCount);
        out.put("safeCount", safeCount);
        out.put("flaggedCommentCount", flaggedComments.size());
        out.put("flaggedComments", flaggedComments);
        out.put("items", results);
        return out;
    }

    private static int riskRank(String level) {
        if ("HIGH".equals(level)) return 3;
        if ("MEDIUM".equals(level)) return 2;
        return 1;
    }

    /** 管理员删除违规帖子。 */
    @DeleteMapping("/posts/{id}")
    public Map<String, Object> deletePost(@PathVariable String id) {
        requireAdmin();
        int n = jdbc.update("DELETE FROM travel_post WHERE id = ?", id);
        if (n > 0) recordAudit("POST_DELETE", "POST", id, null, Map.of());
        return Map.of("ok", n > 0, "id", id);
    }

    /** 社区评论治理列表。 */
    @GetMapping("/comments")
    public List<Map<String, Object>> listComments() {
        requireAdmin();
        return jdbc.queryForList(
                "SELECT c.id, c.post_id AS \"postId\", p.title AS \"postTitle\", c.content, c.likes_count AS \"likesCount\", c.created_at AS \"createdAt\", u.username AS \"authorUsername\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\" " +
                "FROM travel_post_comment c JOIN travel_post p ON p.id = c.post_id JOIN app_user u ON u.id = c.author_id ORDER BY c.created_at DESC LIMIT 100"
        );
    }

    /** 管理员删除违规评论。 */
    @DeleteMapping("/comments/{id}")
    public Map<String, Object> deleteComment(@PathVariable String id) {
        requireAdmin();
        int n = jdbc.update("DELETE FROM travel_post_comment WHERE id = ?", id);
        if (n > 0) recordAudit("COMMENT_DELETE", "COMMENT", id, null, Map.of());
        return Map.of("ok", n > 0, "id", id);
    }

    /** 查看知识库指定攻略文档的切片全文。 */
    @GetMapping("/knowledge/content")
    public Map<String, Object> knowledgeContent(@RequestParam("source") String source) {
        requireAdmin();
        List<String> chunks = jdbc.queryForList(
                "SELECT content FROM vector_store WHERE metadata->>'source' = ? ORDER BY id ASC",
                String.class, source
        );
        return Map.of("source", source, "chunks", chunks);
    }

    /** 用户台账列表（聚合 LEFT JOIN + 可选分页，默认单页上限 100）。 */
    @GetMapping("/users")
    public List<Map<String, Object>> listUsers(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "100") int size) {
        requireAdmin();
        int safeSize = Math.max(1, Math.min(size, 100));
        int safeOffset = (Math.max(1, page) - 1) * safeSize;
        return jdbc.queryForList(
                "SELECT u.id, u.username, COALESCE(NULLIF(u.nickname, ''), u.username) AS \"nickname\", u.role, " +
                "COALESCE(u.status, 'ACTIVE') AS \"status\", u.banned_until AS \"bannedUntil\", " +
                "(u.security_question IS NOT NULL AND u.security_question <> '') AS \"hasSecurity\", " +
                "COALESCE(tc.cnt, 0) AS \"tripCount\", " +
                "COALESCE(pc.cnt, 0) AS \"postCount\", " +
                "COALESCE(fc.cnt, 0) AS \"favoriteCount\" " +
                "FROM app_user u " +
                "LEFT JOIN (SELECT owner_id, COUNT(*) AS cnt FROM trip GROUP BY owner_id) tc ON tc.owner_id = u.id " +
                "LEFT JOIN (SELECT author_id, COUNT(*) AS cnt FROM travel_post GROUP BY author_id) pc ON pc.author_id = u.id " +
                "LEFT JOIN (SELECT owner_id, COUNT(*) AS cnt FROM favorite_place GROUP BY owner_id) fc ON fc.owner_id = u.id " +
                "ORDER BY (u.role = 'ADMIN') DESC, u.id ASC LIMIT ? OFFSET ?",
                safeSize, safeOffset
        );
    }

    /** 封禁（支持限时天数 1..3650 或 0 永久）/ 解除封禁违规用户。 */
    @org.springframework.transaction.annotation.Transactional
    @PatchMapping("/users/{id}/status")
    public Map<String, Object> updateUserStatus(@PathVariable long id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        String status = String.valueOf(body.getOrDefault("status", "ACTIVE")).trim().toUpperCase();
        if (!"ACTIVE".equals(status) && !"BANNED".equals(status)) {
            throw new IllegalArgumentException("状态仅支持 ACTIVE 或 BANNED");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT username, role FROM app_user WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("用户不存在");
        }
        String username = String.valueOf(rows.get(0).get("username"));
        String role = String.valueOf(rows.get(0).get("role"));
        if ("ADMIN".equalsIgnoreCase(role)) {
            throw new IllegalArgumentException("不能封禁系统管理员账号");
        }
        int days = 0;
        if (body.get("durationDays") != null) {
            try {
                days = Integer.parseInt(String.valueOf(body.get("durationDays")));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("封禁天数必须为整数");
            }
            if (days < 0 || days > 3650) {
                throw new IllegalArgumentException("封禁天数范围必须在 0（永久）至 3650 天之间");
            }
        }
        int n;
        if ("BANNED".equals(status) && days > 0) {
            n = jdbc.update("UPDATE app_user SET status = 'BANNED', banned_until = NOW() + (? * INTERVAL '1 day') WHERE id = ?", days, id);
        } else {
            n = jdbc.update("UPDATE app_user SET status = ?, banned_until = NULL WHERE id = ?", status, id);
        }
        if ("BANNED".equals(status) && authService != null) {
            authService.bumpTokenVersionAndRevokeSessions(username);
        }
        String reason = body.get("reason") == null ? null : String.valueOf(body.get("reason")).trim();
        recordAudit("BANNED".equals(status) ? "USER_BAN" : "USER_UNBAN", "USER", username, reason,
                Map.of("userId", id, "status", status, "durationDays", days));
        return Map.of("ok", n > 0, "id", id, "status", status, "durationDays", days);
    }

    /** 管理员审计操作流水。 */
    @GetMapping("/audit-logs")
    public List<Map<String, Object>> listAuditLogs(@RequestParam(defaultValue = "100") int limit) {
        requireAdmin();
        if (auditService == null) {
            return List.of();
        }
        return auditService.listRecent(limit);
    }

    /** 社区内容举报队列。 */
    @GetMapping("/reports")
    public List<Map<String, Object>> listReports(@RequestParam(required = false, defaultValue = "PENDING") String status,
                                                 @RequestParam(defaultValue = "100") int limit) {
        requireAdmin();
        if (reportService == null) {
            return List.of();
        }
        return reportService.listReports(status, limit);
    }

    /** 处理社区内容举报（RESOLVED / DISMISSED）。 */
    @PatchMapping("/reports/{id}")
    public Map<String, Object> handleReport(@PathVariable String id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        if (reportService == null) {
            throw new IllegalStateException("举报服务暂不可用");
        }
        String status = String.valueOf(body.getOrDefault("status", "")).trim().toUpperCase();
        String handleNote = body.get("handleNote") == null ? null : String.valueOf(body.get("handleNote")).trim();
        String admin = currentUser.username().orElse("admin");
        Map<String, Object> out = reportService.handleReport(id, admin, status, handleNote);
        recordAudit("REPORT_" + status, "REPORT", id, handleNote, Map.of("status", status));
        return out;
    }

    private void recordAudit(String action, String targetType, String targetId, String reason, Map<String, Object> detail) {
        if (auditService != null) {
            auditService.record(currentUser.username().orElse("admin"), action, targetType, targetId, reason, detail);
        }
    }

    /** 按用户名封禁违规作者（供 AI 社区治理页直接操作）。 */
    @PostMapping("/users/ban-by-username")
    public Map<String, Object> banByUsername(@RequestBody Map<String, Object> body) {
        requireAdmin();
        String username = String.valueOf(body.getOrDefault("username", "")).trim();
        if (username.isEmpty()) throw new IllegalArgumentException("用户名不能为空");
        Long uid = jdbc.query("SELECT id FROM app_user WHERE username = ?", rs -> rs.next() ? rs.getLong(1) : null, username);
        if (uid == null) throw new ResourceNotFoundException("用户不存在");
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("status", "BANNED");
        req.put("durationDays", body.getOrDefault("durationDays", 0));
        return updateUserStatus(uid, req);
    }

    /** 按用户名解除封禁（供管理端快捷解禁）。 */
    @PostMapping("/users/unban-by-username")
    public Map<String, Object> unbanByUsername(@RequestBody Map<String, Object> body) {
        requireAdmin();
        String username = String.valueOf(body.getOrDefault("username", "")).trim();
        if (username.isEmpty()) throw new IllegalArgumentException("用户名不能为空");
        Long uid = jdbc.query("SELECT id FROM app_user WHERE username = ?", rs -> rs.next() ? rs.getLong(1) : null, username);
        if (uid == null) throw new com.travel.planner.exception.ResourceNotFoundException("用户不存在");
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("status", "ACTIVE");
        return updateUserStatus(uid, req);
    }
}
