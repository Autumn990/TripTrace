package com.travel.planner;

import com.travel.planner.dto.AgentRequest;
import com.travel.planner.dto.AuthRequest;
import com.travel.planner.dto.ChatRequest;
import com.travel.planner.dto.PostRequest;
import com.travel.planner.dto.ProfileUpdateRequest;
import com.travel.planner.dto.RegisterRequest;
import com.travel.planner.dto.ResetPasswordRequest;
import com.travel.planner.dto.SecurityQuestionRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripRequest;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.FavoriteRepository;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CaptchaService;
import com.travel.planner.security.ForbiddenException;
import com.travel.planner.security.JwtUtil;
import com.travel.planner.service.ChatClientFactory;
import com.travel.planner.service.ChatService;
import com.travel.planner.service.IcsExportService;
import com.travel.planner.service.ProfileService;
import com.travel.planner.service.RagService;
import com.travel.planner.service.TravelPostService;
import com.travel.planner.service.ValidationService;
import com.travel.planner.tools.WebSearchTools;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 确定性核心逻辑、云端优先+本地冗余降级、请求 DTO 规范单元测试。
 */
class CoreComplianceTest {

    private final ValidationService validationService = new ValidationService();

    @Test
    void budgetCheckUsesHeadcountWhenPerPerson() {
        TripPlan okPlan = samplePlan(2, "2人", 2100.0,
                new TripPlan.BudgetBreakdown(800.0, 600.0, 300.0, 300.0, 100.0));
        assertTrue(validationService.validate(okPlan, 1000.0, true).isEmpty());

        TripPlan overPlan = samplePlan(2, "2人", 3000.0,
                new TripPlan.BudgetBreakdown(1200.0, 900.0, 400.0, 400.0, 100.0));
        List<String> warnings = validationService.validate(overPlan, 1000.0, true);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("超出预算上限")));
    }

    @Test
    void timeOverlapAndDayCountMismatchAreDetected() {
        TripPlan plan = new TripPlan(
                "杭州两日游", "杭州", 2, "2人", 2000.0, "摘要",
                List.of(new TripPlan.DayPlan(1, "西湖", List.of(
                        new TripPlan.Item("09:00-11:30", "景点", "断桥", "散步", "西湖", 0.0, null),
                        new TripPlan.Item("11:00-12:30", "餐饮", "楼外楼", "午餐", "孤山", 150.0, null)
                ))),
                new TripPlan.BudgetBreakdown(800.0, 600.0, 200.0, 200.0, 200.0),
                List.of("带伞")
        );
        List<String> warnings = validationService.validate(plan, null, true);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("行程天数不一致")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("时间段重叠")));
    }

    @Test
    void requestDtoNormalizationDefaultsToAutoAndIcsExport() {
        TripRequest req = new TripRequest("杭州", 99, "", null, "", List.of(), null, "", true);
        assertEquals(15, req.days());
        assertEquals("2人", req.travelers());
        assertEquals("适中", req.pace());
        assertEquals("auto", req.model());

        ChatRequest chatReq = new ChatRequest(null, "hello", null, true, true);
        ChatRequest chatReq2 = new ChatRequest("  ", "world", null, true, true);
        assertFalse(chatReq.conversationId().isBlank());
        assertFalse("default".equals(chatReq.conversationId()));
        assertFalse(chatReq.conversationId().equals(chatReq2.conversationId()));
        assertEquals("auto", chatReq.model());

        AgentRequest agentReq = new AgentRequest("杭州3天", null, null);
        assertEquals("auto", agentReq.model());

        IcsExportService ics = new IcsExportService();
        String out = ics.export(samplePlan(1, "2人", 1000.0, null), "2026-05-01");
        assertTrue(out.contains("BEGIN:VCALENDAR"));
        assertTrue(out.contains("DTSTART:20260501T090000"));
        assertFalse(out.isBlank());
    }

    @Test
    void cloudFailoverRoutesToLocalOllamaOnErrorOrMissingKey() {
        var memory = MessageWindowChatMemory.builder().maxMessages(10).build();
        ChatModel failingCloud = prompt -> {
            throw new RuntimeException("402 Payment Required / 欠费");
        };
        AtomicBoolean localCalled = new AtomicBoolean(false);
        ChatModel localOllama = prompt -> {
            localCalled.set(true);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("来自本地冗余模型的回复"))));
        };

        // 1) 未配置有效云端 Key 时直接走本地模型
        ChatClientFactory unconfigured = new ChatClientFactory(failingCloud, localOllama, memory, "sk-placeholder", "qwen", true, 60000);
        assertFalse(unconfigured.isCloudConfigured());
        assertEquals(ChatClientFactory.OLLAMA, unconfigured.currentActiveModel());

        // 2) 配置了云端 Key，但调用报错（如欠费/断网）时自动切换至本地冗余模型，并进入冷却窗口
        ChatClientFactory configured = new ChatClientFactory(failingCloud, localOllama, memory, "sk-real-key-123", "qwen", true, 60000);
        assertTrue(configured.isCloudHealthy());
        String result = configured.callWithFailover("auto", c -> c.prompt().user("你好").call().content());
        assertTrue(localCalled.get());
        assertEquals("来自本地冗余模型的回复", result);
        assertFalse(configured.isCloudHealthy());
        assertEquals(ChatClientFactory.OLLAMA, configured.currentActiveModel());
    }

    @Test
    void captchaAndSecurityQuestionPasswordRecoveryFlow() {
        CaptchaService captchaService = new CaptchaService();
        CaptchaService.CaptchaPayload cap = captchaService.generate();
        assertTrue(cap.image().startsWith("data:image/png;base64,"));

        // 模拟内存用户仓库
        Map<String, AppUser> store = new HashMap<>();
        UserRepository repo = new UserRepository(null) {
            @Override
            public Optional<AppUser> findByUsername(String username) {
                return Optional.ofNullable(store.get(username));
            }

            @Override
            public boolean existsByUsername(String username) {
                return store.containsKey(username);
            }

            @Override
            public void insert(String username, String passwordHash) {
                store.put(username, new AppUser(store.size() + 1L, username, passwordHash, "USER", null, null));
            }

            @Override
            public void updateSecurityQuestion(String username, String question, String answerHash) {
                AppUser u = store.get(username);
                store.put(username, new AppUser(u.id(), u.username(), u.passwordHash(), u.role(), question, answerHash));
            }

            @Override
            public void updatePassword(String username, String passwordHash) {
                AppUser u = store.get(username);
                store.put(username, new AppUser(u.id(), u.username(), passwordHash, u.role(), u.securityQuestion(), u.securityAnswerHash()));
            }
        };

        JwtUtil jwt = new JwtUtil("test-secret-key-for-unit-tests-only-32bytes", 3600000);
        AuthService auth = new AuthService(repo, jwt, captchaService);

        // 1) 两次密码不一致拒绝注册
        assertThrows(IllegalArgumentException.class, () ->
                auth.register(new RegisterRequest("alice", "pass123", "pass456", cap.captchaId(), "ABCD")));

        // 2) 错误验证码拒绝注册（且立即销毁验证码防重放）
        assertThrows(IllegalArgumentException.class, () ->
                auth.register(new RegisterRequest("alice", "pass123", "pass123", cap.captchaId(), "WRONG")));
        assertThrows(IllegalArgumentException.class, () ->
                auth.register(new RegisterRequest("alice", "pass123", "pass123", cap.captchaId(), "WRONG")));

        // 3) 兼容登录前先创建用户，校验初始 securityConfigured=false
        var reg = auth.register(new AuthRequest("alice", "pass123"));
        assertFalse(reg.securityConfigured());
        assertFalse(auth.isSecurityConfigured("alice"));

        // 4) 登录后设置密保问题
        auth.setSecurityQuestion("alice", new SecurityQuestionRequest("您最喜欢的旅行目的地是？", "HangZhou"));
        assertTrue(auth.isSecurityConfigured("alice"));
        assertEquals("您最喜欢的旅行目的地是？", auth.getSecurityQuestion("alice"));
        assertTrue(auth.login(new AuthRequest("alice", "pass123")).securityConfigured());

        // 5) 使用可控验证码验证完整注册（双密码 + 验证码）及密保找回重置密码链路
        CaptchaService stubCaptcha = new CaptchaService() {
            @Override
            public void verifyOrThrow(String captchaId, String userCode) {
                if (!"OK".equalsIgnoreCase(userCode)) {
                    throw new IllegalArgumentException("图形验证码不正确");
                }
            }
        };
        AuthService fullAuth = new AuthService(repo, jwt, stubCaptcha);
        var bob = fullAuth.register(new RegisterRequest("bob", "bobpass1", "bobpass1", "cid", "ok"));
        assertFalse(bob.securityConfigured());
        fullAuth.setSecurityQuestion("bob", new SecurityQuestionRequest("您最喜欢的旅行目的地是？", "HangZhou"));

        // 密保答案错误不能重置
        assertThrows(IllegalArgumentException.class, () ->
                fullAuth.resetPassword(new ResetPasswordRequest("bob", "Beijing", "newpass1", "newpass1", "cid", "ok")));

        // 密保答案正确（忽略大小写）+ 验证码正确 -> 成功重置并用新密码登录
        fullAuth.resetPassword(new ResetPasswordRequest("bob", "hangzhou", "newpass1", "newpass1", "cid", "ok"));
        assertTrue(fullAuth.login(new AuthRequest("bob", "newpass1")).securityConfigured());
        assertThrows(IllegalArgumentException.class, () ->
                fullAuth.login(new AuthRequest("bob", "bobpass1")));
    }

    @Test
    void profileEditAvatarValidationAndPostOwnershipFlow() throws Exception {
        Map<String, AppUser> users = new HashMap<>();
        users.put("alice", new AppUser(1L, "alice", "hash", "USER", "城市？", "ans", null, null, null, null));
        users.put("bob", new AppUser(2L, "bob", "hash", "USER", "城市？", "ans", null, null, null, null));

        UserRepository userRepo = new UserRepository(null) {
            @Override
            public Optional<AppUser> findByUsername(String username) {
                return Optional.ofNullable(users.get(username));
            }

            @Override
            public void updateProfile(String username, String nickname, String avatarUrl, String signature, String bio) {
                AppUser u = users.get(username);
                users.put(username, new AppUser(u.id(), u.username(), u.passwordHash(), u.role(),
                        u.securityQuestion(), u.securityAnswerHash(), nickname, avatarUrl, signature, bio));
            }

            @Override
            public void updateAvatar(String username, String avatarUrl) {
                AppUser u = users.get(username);
                users.put(username, new AppUser(u.id(), u.username(), u.passwordHash(), u.role(),
                        u.securityQuestion(), u.securityAnswerHash(), u.nickname(), avatarUrl, u.signature(), u.bio()));
            }
        };

        Map<String, TravelPostRepository.PostView> posts = new HashMap<>();
        TravelPostRepository postRepo = new TravelPostRepository(null) {
            @Override
            public int countByAuthor(long authorId, boolean includePrivate) {
                return (int) posts.values().stream()
                        .filter(p -> p.authorId() == authorId && (includePrivate || "PUBLIC".equals(p.visibility())))
                        .count();
            }

            @Override
            public String insert(long authorId, String title, String destination, String content,
                                 String tripId, TripPlan tripSnapshot, List<String> images, String visibility) {
                String id = "post-" + (posts.size() + 1);
                AppUser author = users.values().stream().filter(u -> u.id() == authorId).findFirst().orElseThrow();
                posts.put(id, new PostView(id, authorId, author.username(), author.displayName(),
                        author.avatarUrl(), author.signature(), title, destination, content,
                        tripId, tripSnapshot, images == null ? List.of() : images, visibility,
                        0, false, 0, 0, false, true, OffsetDateTime.now(), OffsetDateTime.now()));
                return id;
            }

            @Override
            public Optional<PostView> findById(String id, Long viewerId) {
                PostView p = posts.get(id);
                if (p == null) return Optional.empty();
                long vid = viewerId == null ? -1L : viewerId;
                return Optional.of(new PostView(p.id(), p.authorId(), p.authorUsername(), p.authorDisplayName(),
                        p.authorAvatarUrl(), p.authorSignature(), p.title(), p.destination(), p.content(),
                        p.tripId(), p.tripPlan(), p.images(), p.visibility(), p.likesCount(), p.likedByMe(),
                        p.commentsCount(), p.cloneCount(), p.favoritedByMe(), p.authorId() == vid,
                        p.createdAt(), p.updatedAt()));
            }

            @Override
            public List<PostView> listByAuthor(long authorId, Long viewerId, boolean includePrivate) {
                return posts.values().stream()
                        .filter(p -> p.authorId() == authorId && (includePrivate || "PUBLIC".equals(p.visibility())))
                        .map(p -> findById(p.id(), viewerId).orElseThrow())
                        .toList();
            }

            @Override
            public boolean deleteOwned(String id, long authorId) {
                PostView p = posts.get(id);
                if (p != null && p.authorId() == authorId) {
                    posts.remove(id);
                    return true;
                }
                return false;
            }
        };

        TripPlan aliceTrip = samplePlan(2, "2人", 1800.0, null);
        TripRepository tripRepo = new TripRepository(null) {
            @Override
            public List<TripRow> listByOwner(long ownerId) {
                return ownerId == 1L ? List.of(new TripRow("t-alice", "杭州", 2, "杭州游", "{}", null, null)) : List.of();
            }

            @Override
            public Optional<TripPlan> findOwned(String id, long ownerId) {
                return ("t-alice".equals(id) && ownerId == 1L) ? Optional.of(aliceTrip) : Optional.empty();
            }
        };

        FavoriteRepository favRepo = new FavoriteRepository(null) {
            @Override
            public List<FavoriteRow> listByOwner(long ownerId) {
                return List.of();
            }
        };

        ProfileService profileService = new ProfileService(userRepo, postRepo, tripRepo, favRepo);
        TravelPostService postService = new TravelPostService(postRepo, tripRepo, null, userRepo);

        // 1) 更新资料（昵称、头像、签名、简介）
        Map<String, Object> updated = profileService.updateProfile("alice",
                new ProfileUpdateRequest("阿秋", "img/dest-hangzhou.jpg", "心有山海，随走随拍", "喜欢深度人文游和本地菜"));
        assertEquals("阿秋", updated.get("displayName"));
        assertEquals("img/dest-hangzhou.jpg", updated.get("avatarUrl"));
        assertEquals("心有山海，随走随拍", updated.get("signature"));
        assertEquals("喜欢深度人文游和本地菜", updated.get("bio"));

        // 2) 非法 XSS/SVG 头像被拦截
        assertThrows(IllegalArgumentException.class, () ->
                profileService.updateProfile("alice", new ProfileUpdateRequest("阿秋", "javascript:alert(1)", "", "")));
        assertThrows(IllegalArgumentException.class, () ->
                profileService.updateProfile("alice", new ProfileUpdateRequest("阿秋", "data:image/svg+xml;base64,PHN2Zz4=", "", "")));

        // 3) 上传真实图片文件裁剪为 240x240 JPEG DataURL
        BufferedImage img = new BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        MockMultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", baos.toByteArray());
        Map<String, Object> avatarRes = profileService.uploadAvatar("alice", file);
        assertTrue(String.valueOf(avatarRes.get("avatarUrl")).startsWith("data:image/jpeg;base64,"));

        // 4) 公开个人资料不包含密保问题
        Map<String, Object> pub = profileService.getPublicProfile("alice");
        assertFalse(pub.containsKey("securityQuestion"));
        assertEquals("阿秋", pub.get("displayName"));

        // 5) 发帖关联自己的旅行规划，自动填充目的地并保存快照
        var pubPost = postService.create("alice", new PostRequest("杭州两日游实测", "", "非常放松的路线！", "t-alice", "PUBLIC"));
        assertEquals("杭州", pubPost.destination());
        assertEquals("杭州游", pubPost.tripPlan().title());

        // 6) 不能关联他人行程
        assertThrows(IllegalArgumentException.class, () ->
                postService.create("bob", new PostRequest("偷挂行程", "杭州", "内容", "t-alice", "PUBLIC")));

        // 7) 私密帖仅作者自己可见，他人访问抛 ForbiddenException
        var privPost = postService.create("alice", new PostRequest("私人备忘贴", "北京", "行程草稿", "", "PRIVATE"));
        assertEquals(2, postService.listMine("alice", "all").size());
        assertEquals(1, postService.listByUsername("alice", "bob").size());
        assertThrows(ForbiddenException.class, () -> postService.getDetail(privPost.id(), "bob"));
        assertThrows(ForbiddenException.class, () -> postService.delete(pubPost.id(), "bob"));
    }

    @Test
    void ragDestinationGatingSearchTermAndChatLoopDetection() {
        Document hzDoc = Document.builder()
                .id("hz-1")
                .text("杭州西湖二日游：上午游览断桥残雪与孤山，下午灵隐寺。")
                .metadata(Map.of("source", "杭州二日游攻略.md", "city", "杭州"))
                .score(0.71)
                .build();
        Document xmDoc = Document.builder()
                .id("xm-1")
                .text("厦门鼓浪屿三日游：漫步环岛路与曾厝垵。")
                .metadata(Map.of("source", "厦门三日游攻略.md", "city", "厦门"))
                .score(0.61)
                .build();

        VectorStore stubStore = new VectorStore() {
            @Override public void add(List<Document> documents) {}
            @Override public void delete(List<String> idList) {}
            @Override public void delete(Filter.Expression filterExpression) {}
            @Override
            public List<Document> similaritySearch(SearchRequest request) {
                if (request.getFilterExpression() != null
                        && request.getFilterExpression().toString().contains("杭州")) {
                    return List.of(hzDoc);
                }
                return List.of(xmDoc, hzDoc);
            }
        };

        RagService rag = new RagService(stubStore, 4, 0.66);
        // 1) "去日本" 不应在只有杭州/厦门的向量库中误命中
        assertEquals("", rag.retrieveContext("去日本", 600));
        assertEquals("", rag.retrieveContext("大理三日游", 600));

        // 2) "去杭州旅游" 正常按向量匹配召回杭州攻略，且使用干净分隔格式
        String hzHit = rag.retrieveContext("去杭州玩两天", 600);
        assertTrue(hzHit.contains("杭州二日游攻略.md"));
        assertTrue(hzHit.contains("西湖"));
        assertFalse(hzHit.contains("厦门"));

        // 3) 联网搜索词提取
        assertEquals("日本", WebSearchTools.extractSearchTerm("去日本"));
        assertEquals("大理", WebSearchTools.extractSearchTerm("想去大理旅游3天"));

        // 4) 流式循环输出截断检测
        String normal = "第1天：游览断桥与白堤，午餐品尝东坡肉。\n第2天：前往灵隐寺与九溪烟树，下午返程。";
        assertEquals(-1, ChatService.detectLoopStopLength(normal));

        String looped = "为您规划杭州行程：\n"
                + "- **18:00-20:00 湖滨三公园夜市**：提供各种小吃。\n"
                + "- **18:00-20:00 湖滨三公园夜市**：提供各种小吃。\n"
                + "- **18:00-20:00 湖滨三公园夜市**：提供各种小吃。\n";
        int cutAt = ChatService.detectLoopStopLength(looped);
        assertTrue(cutAt > 0 && cutAt < looped.length());
        assertEquals("为您规划杭州行程：\n- **18:00-20:00 湖滨三公园夜市**：提供各种小吃。\n- **18:00-20:00 湖滨三公园夜市**：提供各种小吃。\n",
                looped.substring(0, cutAt));
    }

    @Test
    void step1SecurityHardeningCoversJwtRoleSsrfChatIsolationTripDeletionAndExceptionSafety() {
        // 1) JWT 角色透传与生产环境默认密钥 fail-fast
        JwtUtil jwt = new JwtUtil("custom-strong-test-secret-key-32-bytes-minimum", 3600_000L);
        String adminToken = jwt.generate("adminUser", "ADMIN");
        JwtUtil.JwtPrincipal principal = jwt.parse(adminToken);
        assertEquals("adminUser", principal.username());
        assertEquals("ADMIN", principal.role());

        var prodEnv = new org.springframework.mock.env.MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        assertThrows(IllegalStateException.class, () ->
                new JwtUtil("ai-travel-planner-dev-secret-change-me-2026", 3600_000L, prodEnv));

        // 2) TicketTools SSRF 防护：拦截回环、内网、云元数据、非标准端口、非 HTTP 协议与 userinfo
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("http://127.0.0.1:11434/api/tags"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("http://localhost/api/status"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("http://169.254.169.254/latest/meta-data/"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("http://10.0.0.1/internal"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("http://192.168.1.1/admin"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("http://[::1]/secret"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("file:///etc/passwd"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("https://user:pass@example.com/"));
        assertThrows(IllegalArgumentException.class, () ->
                com.travel.planner.tools.TicketTools.validatePublicHttpUrl("https://example.com:8443/test"));

        // 3) IngestionService 文件名清洗：剥离路径穿越与控制字符
        assertEquals("guide.md", com.travel.planner.service.IngestionService.sanitizeSourceName("../../etc/guide.md"));
        assertEquals("a' || source != 'x.md",
                com.travel.planner.service.IngestionService.sanitizeSourceName("dir\\a' || source != 'x.md"));

        // 4) ChatService 会话属主隔离：禁止匿名或其他用户读写已落库会话
        var convRepo = new com.travel.planner.repository.ConversationRepository(null) {
            @Override
            public Optional<Long> ownerOf(String conversationId) {
                return "conv-alice".equals(conversationId) ? Optional.of(1L) : Optional.empty();
            }
        };
        var userRepo = new UserRepository(null) {
            @Override
            public Optional<AppUser> findByUsername(String username) {
                if ("alice".equals(username)) return Optional.of(new AppUser(1L, "alice", "h", "USER"));
                if ("bob".equals(username)) return Optional.of(new AppUser(2L, "bob", "h", "USER"));
                return Optional.empty();
            }
        };
        AuthService auth = new AuthService(userRepo, jwt, new CaptchaService());
        ChatService chatService = new ChatService(null, MessageWindowChatMemory.builder().build(),
                null, null, null, convRepo, new com.travel.planner.security.CurrentUser(), auth);
        assertEquals(1L, chatService.assertConversationAccess("conv-alice", "alice"));
        assertThrows(ForbiddenException.class, () -> chatService.assertConversationAccess("conv-alice", "bob"));
        assertThrows(ForbiddenException.class, () -> chatService.assertConversationAccess("conv-alice", null));

        // 5) TripService 删除后不再从游客内存 TripStore 复活暴露
        com.travel.planner.service.TripStore tripStore = new com.travel.planner.service.TripStore(20);
        Map<String, TripPlan> dbTrips = new HashMap<>();
        TripRepository tripRepo = new TripRepository(null) {
            @Override
            public void save(String id, long ownerId, TripPlan plan) {
                dbTrips.put(id, plan);
            }

            @Override
            public boolean existsById(String id) {
                return dbTrips.containsKey(id);
            }

            @Override
            public Optional<TripPlan> findOwned(String id, long ownerId) {
                return ownerId == 1L ? Optional.ofNullable(dbTrips.get(id)) : Optional.empty();
            }

            @Override
            public boolean deleteOwned(String id, long ownerId) {
                return ownerId == 1L && dbTrips.remove(id) != null;
            }
        };
        AtomicBoolean loggedIn = new AtomicBoolean(true);
        com.travel.planner.security.CurrentUser stubCurrent = new com.travel.planner.security.CurrentUser() {
            @Override
            public Optional<String> username() {
                return loggedIn.get() ? Optional.of("alice") : Optional.empty();
            }
        };
        com.travel.planner.service.TripService tripService = new com.travel.planner.service.TripService(
                null, null, tripStore, tripRepo, stubCurrent, auth, validationService, null);
        var saved = tripService.saveOwnedCopy(samplePlan(2, "2人", 1600.0, null), 1L);
        assertTrue(tripService.deleteMine(saved.id()));
        loggedIn.set(false);
        assertThrows(com.travel.planner.exception.ResourceNotFoundException.class,
                () -> tripService.getPlan(saved.id()));

        // 6) GlobalExceptionHandler 处理 null message 不抛 NPE，且 404/401 语义清晰
        var handler = new com.travel.planner.controller.GlobalExceptionHandler();
        var resp = handler.badRequest(new IllegalArgumentException((String) null));
        assertEquals(400, resp.getStatusCode().value());
        assertTrue(resp.getBody() != null && resp.getBody().get("error") != null && "BAD_REQUEST".equals(resp.getBody().get("code")));
        assertEquals(404, handler.notFound(new com.travel.planner.exception.ResourceNotFoundException("不存在")).getStatusCode().value());
        assertEquals(401, handler.unauthorized(new com.travel.planner.exception.UnauthorizedException("未登录")).getStatusCode().value());

        // 7) ReviseController 不再吞掉 ForbiddenException
        com.travel.planner.service.ReviseService failingRevise = new com.travel.planner.service.ReviseService(
                null, tripRepo, stubCurrent, auth, new com.travel.planner.service.TripDiffService(), validationService) {
            @Override
            public ReviseResult revise(String tripId, String instruction, String model) {
                throw new ForbiddenException("无权访问该行程");
            }
        };
        var reviseController = new com.travel.planner.controller.ReviseController(failingRevise);
        assertThrows(ForbiddenException.class, () ->
                reviseController.revise("t1", new com.travel.planner.dto.ReviseRequest("改预算", "auto")));
    }

    @Test
    void step2And3CoverManualEditingEnhancedValidationRichDiffExportAndQuerySafety() throws Exception {
        // 1) TripRequest 拦截负数预算与非法日期
        assertThrows(IllegalArgumentException.class, () ->
                new TripRequest("杭州", 3, "2人", -100.0, "适中", List.of(), null, "auto", true));
        assertThrows(IllegalArgumentException.class, () ->
                new TripRequest("杭州", 3, "2人", 1000.0, "适中", List.of(), "2026-02-30", "auto", true));

        // 2) ValidationService：跨午夜时段放行、请求天数对齐、条目费用总和与负数检查
        TripPlan crossNightOk = new TripPlan(
                "重庆夜游", "重庆", 1, "2人", 800.0, "山城夜景",
                List.of(new TripPlan.DayPlan(1, "夜景", List.of(
                        new TripPlan.Item("22:00-01:00", "餐饮", "夜市火锅", "夜宵", "解放碑", 200.0, null)
                ))),
                new TripPlan.BudgetBreakdown(300.0, 200.0, 100.0, 100.0, 100.0),
                List.of()
        );
        assertTrue(validationService.validate(crossNightOk, 1000.0, true, 1).isEmpty());
        List<String> expectedDaysWarn = validationService.validate(crossNightOk, 1000.0, true, 3);
        assertTrue(expectedDaysWarn.stream().anyMatch(w -> w.contains("请求为 3 天")));

        TripPlan badCostPlan = new TripPlan(
                "预算异常", "杭州", 1, "2人", 500.0, "测试",
                List.of(new TripPlan.DayPlan(1, "D1", List.of(
                        new TripPlan.Item("09:00-11:00", "景点", "A", "游览", "西湖", -50.0, null),
                        new TripPlan.Item("13:00-15:00", "餐饮", "B", "午饭", "湖滨", 1200.0, null)
                ))),
                new TripPlan.BudgetBreakdown(200.0, 200.0, 50.0, 50.0, 0.0),
                List.of()
        );
        List<String> costWarnings = validationService.validate(badCostPlan, 500.0, true, 1);
        assertTrue(costWarnings.stream().anyMatch(w -> w.contains("负数费用")));
        assertTrue(costWarnings.stream().anyMatch(w -> w.contains("每日活动条目费用之和")));

        // 3) TripService 预算重算与稳定 itemId 补全
        TripPlan rawManual = new TripPlan(
                "手动杭州游", "杭州", 1, "2人", null, "自定义",
                List.of(new TripPlan.DayPlan(1, "西湖线", List.of(
                        new TripPlan.Item("09:00-11:30", "景点", "灵隐寺", "祈福", "灵隐路", 75.0, null),
                        new TripPlan.Item("12:00-13:30", "餐饮", "知味观", "午餐", "仁和路", 180.0, null),
                        new TripPlan.Item("20:00-22:00", "住宿", "西湖民宿", "入住", "南山路", 500.0, null)
                ))),
                null, List.of()
        );
        TripPlan recalced = com.travel.planner.service.TripService.recalculateBudget(
                com.travel.planner.service.TripService.ensureItemIds(rawManual));
        assertEquals(755.0, recalced.budgetEstimate());
        assertEquals(500.0, recalced.budgetBreakdown().accommodation());
        assertEquals(180.0, recalced.budgetBreakdown().food());
        assertEquals(75.0, recalced.budgetBreakdown().tickets());
        assertTrue(recalced.dayPlans().get(0).items().stream().allMatch(i -> i.id() != null && !i.id().isBlank()));

        // 4) TripDiffService 检测时间/费用/预算调整（modified）
        TripPlan afterEdit = new TripPlan(
                recalced.title(), recalced.destination(), recalced.days(), recalced.travelers(), 600.0,
                recalced.summary(),
                List.of(new TripPlan.DayPlan(1, "西湖线", List.of(
                        new TripPlan.Item("14:00-16:30", "景点", "灵隐寺", "祈福", "灵隐路", 75.0, null,
                                "manual", null, recalced.dayPlans().get(0).items().get(0).id(), null, null, null),
                        recalced.dayPlans().get(0).items().get(1),
                        recalced.dayPlans().get(0).items().get(2)
                ))),
                recalced.budgetBreakdown(), recalced.tips()
        );
        var diff = new com.travel.planner.service.TripDiffService().diff(recalced, afterEdit);
        assertEquals(0, diff.added().size());
        assertEquals(0, diff.removed().size());
        assertTrue(diff.modified().stream().anyMatch(m -> m.contains("14:00-16:30")));
        assertTrue(diff.modified().stream().anyMatch(m -> m.contains("预估总预算")));

        // 5) IcsExportService：无 startDate 时也生成合规 DTSTAMP + DTSTART + 唯一 UID，且支持跨午夜
        IcsExportService ics = new IcsExportService();
        String icsText = ics.export(crossNightOk, null);
        assertTrue(icsText.contains("DTSTAMP:"));
        assertTrue(icsText.contains("DTSTART:"));
        assertTrue(icsText.contains("DTEND:"));

        // 6) PdfExportService：含换行符、制表符与 emoji 的行程单导出不崩溃
        TripPlan multilinePlan = new TripPlan(
                "杭州测试\n标题", "杭州", 1, "2人", 1000.0, "第一行摘要\n第二行摘要\t带制表符😀",
                List.of(new TripPlan.DayPlan(1, "西湖\n漫步", List.of(
                        new TripPlan.Item("09:00-11:00", "景点", "断桥", "介绍行1\r\n介绍行2", "西湖", 0.0, "贴士1\n贴士2")
                ))),
                new TripPlan.BudgetBreakdown(400.0, 300.0, 100.0, 100.0, 100.0),
                List.of("带伞\n穿舒适鞋")
        );
        byte[] pdfBytes = new com.travel.planner.service.PdfExportService().export(multilinePlan);
        assertTrue(pdfBytes.length > 500);

        // 7) RagService 不误将口语动词短语识别为目的地，LIKE 转义正确处理反斜杠
        assertEquals("", RagService.inferPlaceHint("想去吃火锅玩"));
        assertEquals("a\\\\\\%\\_b", TravelPostRepository.normalizeLike("a\\%_b"));
    }

    @Test
    void destinationServicePresetsAndTemplatesValid() {
        com.travel.planner.security.CurrentUser anonymous = new com.travel.planner.security.CurrentUser() {
            @Override
            public java.util.Optional<String> username() {
                return java.util.Optional.empty();
            }
        };
        com.travel.planner.service.DestinationService svc =
                new com.travel.planner.service.DestinationService(null, anonymous, null);

        var hot = svc.listHotDestinations();
        // 内置热门目的地城市（目的地页当前 9 城：杭州/成都/北京/西安/重庆/厦门/大理/京都/大阪）
        assertEquals(9, hot.size());
        assertTrue(hot.stream().anyMatch(d -> "hangzhou".equals(d.cityCode()) && "杭州".equals(d.name())));
        assertTrue(hot.stream().anyMatch(d -> "dali".equals(d.cityCode()) && "大理".equals(d.name())));

        ValidationService validation = new ValidationService(null);
        for (var cityCard : hot) {
            var detail = svc.getCityDetail(cityCard.cityCode());
            assertTrue(detail.landmarks().size() >= 4 && detail.landmarks().size() <= 8);
            assertEquals(2, detail.routes().size());
            for (var lm : detail.landmarks()) {
                assertFalse(lm.favorited());
            }
            for (var route : detail.routes()) {
                TripPlan plan = svc.findTemplatePlan(route.templateId());
                assertEquals(route.days(), plan.days());
                assertEquals(route.days(), plan.dayPlans().size());
                assertTrue(validation.validate(plan, plan.budgetLimit(), true, plan.days()).isEmpty(),
                        "Template " + route.templateId() + " should have no validation warnings");
            }
        }

        assertThrows(com.travel.planner.exception.ResourceNotFoundException.class,
                () -> svc.getCityDetail("unknown-city"));
        assertThrows(com.travel.planner.exception.ResourceNotFoundException.class,
                () -> svc.findTemplatePlan("missing-tpl"));
    }

    private TripPlan samplePlan(int days, String travelers, Double total, TripPlan.BudgetBreakdown breakdown) {
        List<TripPlan.DayPlan> dayPlans = new java.util.ArrayList<>();
        for (int i = 1; i <= days; i++) {
            dayPlans.add(new TripPlan.DayPlan(i, "主题" + i, List.of(
                    new TripPlan.Item("09:00-11:00", "景点", "西湖" + i, "游览", "杭州", 0.0, null)
            )));
        }
        return new TripPlan("杭州游", "杭州", days, travelers, total, "摘要", dayPlans, breakdown, List.of());
    }
}
