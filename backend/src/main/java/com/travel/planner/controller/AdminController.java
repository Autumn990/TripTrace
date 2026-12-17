package com.travel.planner.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.DestinationDetailVO;
import com.travel.planner.dto.DestinationHotVO;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import com.travel.planner.service.DestinationService;
import com.travel.planner.service.KnowledgeService;
import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 管理员后台接口：RBAC 校验 + 运营总览 + 热门推荐运营 + 社区治理 + 用户台账。 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final JdbcTemplate jdbc;
    private final CurrentUser currentUser;
    private final UserRepository userRepository;
    private final DestinationService destinationService;
    private final KnowledgeService knowledgeService;
    private final ObjectMapper objectMapper;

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
            if (userRepository.findByUsername("admin").isEmpty()) {
                jdbc.update(
                        "INSERT INTO app_user (username, password_hash, role, nickname) VALUES (?, ?, 'ADMIN', '系统管理员') ON CONFLICT (username) DO NOTHING",
                        "admin", new BCryptPasswordEncoder().encode("admin1234")
                );
            } else {
                jdbc.update("UPDATE app_user SET role = 'ADMIN' WHERE username = 'admin'");
            }
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM destinations", Integer.class);
            if (count != null && count == 0) {
                for (DestinationHotVO hot : destinationService.listHotDestinations()) {
                    DestinationDetailVO detail = destinationService.getCityDetail(hot.cityCode());
                    String json = objectMapper.writeValueAsString(detail);
                    jdbc.update(
                            "INSERT INTO destinations (city_code, name, region, subtitle, cover_url, recommended_days, budget_per_person, detail_json, heat_score, is_pinned, is_active) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, FALSE, TRUE) ON CONFLICT (city_code) DO NOTHING",
                            hot.cityCode(), hot.name(), hot.region(), hot.subtitle(), hot.coverUrl(),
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
                "SELECT city_code AS \"cityCode\", name, region, subtitle, cover_url AS \"coverUrl\", recommended_days AS \"recommendedDays\", budget_per_person AS \"budgetPerPerson\", heat_score AS \"heatScore\", is_pinned AS \"isPinned\", is_active AS \"isActive\" FROM destinations ORDER BY is_pinned DESC, heat_score DESC, name ASC"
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
        String subtitle = String.valueOf(body.getOrDefault("subtitle", name + "热门城市漫游推荐")).trim();
        String coverUrl = String.valueOf(body.getOrDefault("coverUrl", "img/banner-hero.jpg")).trim();
        if (coverUrl.isEmpty()) coverUrl = "img/banner-hero.jpg";
        String recommendedDays = String.valueOf(body.getOrDefault("recommendedDays", "3-4天")).trim();
        int budget = 2000;
        try {
            if (body.get("budgetPerPerson") != null) {
                budget = Math.max(100, Integer.parseInt(String.valueOf(body.get("budgetPerPerson"))));
            }
        } catch (NumberFormatException ignored) {
        }
        DestinationDetailVO detail = new DestinationDetailVO(
                cityCode, name, name + " · 精选旅行灵感", subtitle, "热门城市", coverUrl,
                "四季皆宜", recommendedDays, budget, List.of(), List.of()
        );
        try {
            String json = objectMapper.writeValueAsString(detail);
            jdbc.update(
                    "INSERT INTO destinations (city_code, name, region, subtitle, cover_url, recommended_days, budget_per_person, detail_json, heat_score, is_pinned, is_active) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 80, FALSE, TRUE) " +
                    "ON CONFLICT (city_code) DO UPDATE SET name = EXCLUDED.name, region = EXCLUDED.region, subtitle = EXCLUDED.subtitle, cover_url = EXCLUDED.cover_url, recommended_days = EXCLUDED.recommended_days, budget_per_person = EXCLUDED.budget_per_person, detail_json = EXCLUDED.detail_json, updated_at = NOW()",
                    cityCode, name, region, subtitle, coverUrl, recommendedDays, budget, json
            );
            return Map.of("ok", true, "cityCode", cityCode, "name", name);
        } catch (Exception e) {
            throw new IllegalStateException("保存城市失败：" + e.getMessage());
        }
    }

    /** 编辑 / 置顶 / 上下架热门目的地。 */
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
        if (body.containsKey("subtitle") && body.get("subtitle") != null) {
            jdbc.update("UPDATE destinations SET subtitle = ?, updated_at = NOW() WHERE city_code = ?",
                    String.valueOf(body.get("subtitle")).trim(), cityCode);
        }
        if (body.containsKey("budgetPerPerson") && body.get("budgetPerPerson") != null) {
            try {
                int b = Math.max(100, Integer.parseInt(String.valueOf(body.get("budgetPerPerson"))));
                jdbc.update("UPDATE destinations SET budget_per_person = ?, updated_at = NOW() WHERE city_code = ?", b, cityCode);
            } catch (NumberFormatException ignored) {
            }
        }
        return Map.of("ok", true, "cityCode", cityCode);
    }

    /** 删除热门目的地。 */
    @DeleteMapping("/destinations/{cityCode}")
    public Map<String, Object> deleteDestination(@PathVariable String cityCode) {
        requireAdmin();
        int n = jdbc.update("DELETE FROM destinations WHERE city_code = ?", cityCode);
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
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT city_code, name FROM destinations");
            for (Map<String, Object> row : rows) {
                String code = String.valueOf(row.get("city_code"));
                String name = String.valueOf(row.get("name"));
                Integer trips = jdbc.queryForObject("SELECT COUNT(*) FROM trip WHERE destination ILIKE ?", Integer.class, "%" + name + "%");
                Integer posts = jdbc.queryForObject("SELECT COUNT(*) FROM travel_post WHERE destination ILIKE ?", Integer.class, "%" + name + "%");
                Integer favs = jdbc.queryForObject("SELECT COUNT(*) FROM favorite_place WHERE location ILIKE ? OR name ILIKE ?", Integer.class, "%" + name + "%", "%" + name + "%");
                int score = 50 + (trips == null ? 0 : trips * 3) + (posts == null ? 0 : posts * 2) + (favs == null ? 0 : favs);
                jdbc.update("UPDATE destinations SET heat_score = ?, updated_at = NOW() WHERE city_code = ?", score, code);
            }
            return Map.of("ok", true, "updated", rows.size());
        } catch (Exception e) {
            return Map.of("ok", false, "message", e.getMessage());
        }
    }

    /** 社区帖子治理列表。 */
    @GetMapping("/posts")
    public List<Map<String, Object>> listPosts(@RequestParam(required = false, defaultValue = "") String q) {
        requireAdmin();
        String kw = q == null ? "" : q.trim();
        List<Map<String, Object>> rows;
        if (kw.isEmpty()) {
            rows = jdbc.queryForList(
                    "SELECT p.id, p.title, p.destination, p.content, p.images::text AS \"imagesJson\", p.visibility, p.likes_count AS \"likesCount\", p.clone_count AS \"cloneCount\", p.created_at AS \"createdAt\", u.username AS \"authorUsername\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\" " +
                    "FROM travel_post p JOIN app_user u ON u.id = p.author_id ORDER BY p.created_at DESC LIMIT 100"
            );
        } else {
            String like = "%" + kw + "%";
            rows = jdbc.queryForList(
                    "SELECT p.id, p.title, p.destination, p.content, p.images::text AS \"imagesJson\", p.visibility, p.likes_count AS \"likesCount\", p.clone_count AS \"cloneCount\", p.created_at AS \"createdAt\", u.username AS \"authorUsername\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\" " +
                    "FROM travel_post p JOIN app_user u ON u.id = p.author_id WHERE p.title ILIKE ? OR p.destination ILIKE ? OR u.username ILIKE ? ORDER BY p.created_at DESC LIMIT 100",
                    like, like, like
            );
        }
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (Map<String, Object> row : rows) {
            Object raw = row.remove("imagesJson");
            List<String> imgs = List.of();
            if (raw != null) {
                try {
                    imgs = mapper.readValue(String.valueOf(raw), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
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
        return Map.of("ok", n > 0, "id", id, "visibility", "PRIVATE");
    }

    /** 管理员恢复帖子公开展示（转为 PUBLIC）。 */
    @PatchMapping("/posts/{id}/restore")
    public Map<String, Object> restorePost(@PathVariable String id) {
        requireAdmin();
        int n = jdbc.update("UPDATE travel_post SET visibility = 'PUBLIC', updated_at = NOW() WHERE id = ?", id);
        return Map.of("ok", n > 0, "id", id, "visibility", "PUBLIC");
    }

    /** AI 治理：一键扫描全站社区帖子，锁定敏感词与违规风险。 */
    @PostMapping("/ai-audit/scan")
    public Map<String, Object> aiAuditScan(@RequestBody(required = false) Map<String, Object> body) {
        requireAdmin();
        // 依据《网络安全法》《网络信息内容生态治理规定》《刑法》等法律法规分级设定：
        // 高风险：涉及暴恐邪教、黄赌毒、枪爆违禁、电信网络诈骗、非法集资及违法黑产等法律红线
        List<String> highWords = new java.util.ArrayList<>(List.of(
                "赌博", "博彩", "网赌", "六合彩", "色情", "招嫖", "卖淫", "毒品", "冰毒", "大麻", "摇头丸",
                "枪支", "弹药", "炸药", "管制刀具", "暴恐", "恐怖袭击", "邪教", "自杀教学", "反动",
                "诈骗", "电信诈骗", "洗钱", "跑分", "刷单", "套现", "非法集资", "传销", "假币", "假证",
                "代开发票", "办假证", "窃听器", "迷药", "外挂", "违禁品", "黑产", "买卖个人信息", "偷拍"
        ));
        // 中风险：涉及违规广告导流、旅游黑产/黄牛倒票、低价陷阱及人身攻击等需人工复核内容
        List<String> mediumWords = new java.util.ArrayList<>(List.of(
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
                "SELECT p.id, p.title, p.destination, p.content, p.images::text AS \"imagesJson\", p.visibility, u.username AS \"authorUsername\", COALESCE(NULLIF(u.nickname, ''), u.username) AS \"authorName\", COALESCE(u.status, 'ACTIVE') AS \"authorStatus\" " +
                "FROM travel_post p JOIN app_user u ON u.id = p.author_id ORDER BY p.created_at DESC LIMIT 200"
        );
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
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
            String authorStatus = String.valueOf(p.getOrDefault("authorStatus", "ACTIVE"));
            String suggestion;

            if ("HIGH".equals(level)) {
                highCount++;
                // 涉及法律红线：AI 自动下架违规帖子，并对非管理员作者自动封禁（命中>=2个高危词永久封禁，否则封禁7天）
                jdbc.update("DELETE FROM travel_post WHERE id = ?", postId);
                visibility = "REMOVED";
                if (!"admin".equalsIgnoreCase(authorUsername) && !authorUsername.isBlank()) {
                    if (hits.size() >= 2) {
                        jdbc.update("UPDATE app_user SET status = 'BANNED', banned_until = NULL WHERE username = ?", authorUsername);
                        suggestion = "命中多项法律红线，AI 已自动下架帖子并永久封禁作者账号";
                    } else {
                        jdbc.update("UPDATE app_user SET status = 'BANNED', banned_until = NOW() + INTERVAL '7 days' WHERE username = ?", authorUsername);
                        suggestion = "命中法律红线，AI 已自动下架帖子并封禁作者账号 7 天";
                    }
                    authorStatus = "BANNED";
                } else {
                    suggestion = "命中法律红线，AI 已自动下架违规帖子";
                }
            } else if ("MEDIUM".equals(level)) {
                mediumCount++;
                if ("PUBLIC".equalsIgnoreCase(visibility)) {
                    jdbc.update("UPDATE travel_post SET visibility = 'PRIVATE', updated_at = NOW() WHERE id = ?", postId);
                    visibility = "PRIVATE";
                    suggestion = "疑似违规营销或导流内容，AI 已自动隐藏（转为私密）";
                } else {
                    suggestion = "疑似违规营销或导流内容，当前已处于隐藏状态";
                }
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
            item.put("authorStatus", authorStatus);
            item.put("riskLevel", level);
            item.put("hitWords", hits);
            item.put("suggestion", suggestion);
            List<String> imgs = List.of();
            Object rawImgs = p.get("imagesJson");
            if (rawImgs != null) {
                try {
                    imgs = mapper.readValue(String.valueOf(rawImgs), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
                } catch (Exception ignored) {
                }
            }
            item.put("images", imgs == null ? List.of() : imgs);
            results.add(item);
        }
        results.sort((a, b) -> Integer.compare(riskRank(String.valueOf(b.get("riskLevel"))), riskRank(String.valueOf(a.get("riskLevel")))));

        // 同步扫描评论区：命中高危法律红线自动删除评论并封禁作者，命中中危违规内容自动删除评论
        int removedCommentCount = 0;
        List<Map<String, Object>> comments = jdbc.queryForList(
                "SELECT c.id, c.content, u.username AS \"authorUsername\" " +
                "FROM travel_post_comment c JOIN app_user u ON u.id = c.author_id ORDER BY c.created_at DESC LIMIT 300"
        );
        for (Map<String, Object> c : comments) {
            String cText = String.valueOf(c.getOrDefault("content", "")).toLowerCase();
            int cHighHits = 0;
            boolean cMediumHit = false;
            for (String w : highWords) {
                if (cText.contains(w.toLowerCase())) cHighHits++;
            }
            for (String w : mediumWords) {
                if (cText.contains(w.toLowerCase())) { cMediumHit = true; break; }
            }
            if (cHighHits > 0 || cMediumHit) {
                jdbc.update("DELETE FROM travel_post_comment WHERE id = ?", c.get("id"));
                removedCommentCount++;
                String cAuthor = String.valueOf(c.getOrDefault("authorUsername", ""));
                if (cHighHits > 0 && !"admin".equalsIgnoreCase(cAuthor) && !cAuthor.isBlank()) {
                    if (cHighHits >= 2) {
                        jdbc.update("UPDATE app_user SET status = 'BANNED', banned_until = NULL WHERE username = ?", cAuthor);
                    } else {
                        jdbc.update("UPDATE app_user SET status = 'BANNED', banned_until = NOW() + INTERVAL '7 days' WHERE username = ?", cAuthor);
                    }
                }
            }
        }

        return Map.of(
                "total", posts.size(),
                "highCount", highCount,
                "mediumCount", mediumCount,
                "safeCount", safeCount,
                "removedCommentCount", removedCommentCount,
                "items", results
        );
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

    /** 用户台账列表。 */
    @GetMapping("/users")
    public List<Map<String, Object>> listUsers() {
        requireAdmin();
        return jdbc.queryForList(
                "SELECT u.id, u.username, COALESCE(NULLIF(u.nickname, ''), u.username) AS \"nickname\", u.role, COALESCE(u.status, 'ACTIVE') AS \"status\", u.banned_until AS \"bannedUntil\", " +
                "(u.security_question IS NOT NULL AND u.security_question <> '') AS \"hasSecurity\", " +
                "(SELECT COUNT(*) FROM trip t WHERE t.owner_id = u.id) AS \"tripCount\", " +
                "(SELECT COUNT(*) FROM travel_post p WHERE p.author_id = u.id) AS \"postCount\", " +
                "(SELECT COUNT(*) FROM favorite_place f WHERE f.owner_id = u.id) AS \"favoriteCount\" " +
                "FROM app_user u ORDER BY (u.role = 'ADMIN') DESC, u.id ASC"
        );
    }

    /** 封禁（支持限时天数或永久）/ 解除封禁违规用户。 */
    @PatchMapping("/users/{id}/status")
    public Map<String, Object> updateUserStatus(@PathVariable long id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        String status = String.valueOf(body.getOrDefault("status", "ACTIVE")).trim().toUpperCase();
        if (!"ACTIVE".equals(status) && !"BANNED".equals(status)) {
            throw new IllegalArgumentException("状态仅支持 ACTIVE 或 BANNED");
        }
        String role = jdbc.queryForObject("SELECT role FROM app_user WHERE id = ?", String.class, id);
        if ("ADMIN".equalsIgnoreCase(role)) {
            throw new IllegalArgumentException("不能封禁系统管理员账号");
        }
        int days = 0;
        if (body.get("durationDays") != null) {
            try { days = Math.max(0, Integer.parseInt(String.valueOf(body.get("durationDays")))); } catch (NumberFormatException ignored) {}
        }
        int n;
        if ("BANNED".equals(status) && days > 0) {
            n = jdbc.update("UPDATE app_user SET status = 'BANNED', banned_until = NOW() + (? * INTERVAL '1 day') WHERE id = ?", days, id);
        } else {
            n = jdbc.update("UPDATE app_user SET status = ?, banned_until = NULL WHERE id = ?", status, id);
        }
        return Map.of("ok", n > 0, "id", id, "status", status, "durationDays", days);
    }

    /** 按用户名封禁违规作者（供 AI 社区治理页直接操作）。 */
    @PostMapping("/users/ban-by-username")
    public Map<String, Object> banByUsername(@RequestBody Map<String, Object> body) {
        requireAdmin();
        String username = String.valueOf(body.getOrDefault("username", "")).trim();
        if (username.isEmpty()) throw new IllegalArgumentException("用户名不能为空");
        Long uid = jdbc.queryForObject("SELECT id FROM app_user WHERE username = ?", Long.class, username);
        if (uid == null) throw new IllegalArgumentException("未找到用户：" + username);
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
