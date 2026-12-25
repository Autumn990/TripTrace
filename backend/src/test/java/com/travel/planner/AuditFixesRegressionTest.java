package com.travel.planner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.controller.AdminController;
import com.travel.planner.controller.DestinationController;
import com.travel.planner.dto.DestinationDetailVO;
import com.travel.planner.dto.PageResponse;
import com.travel.planner.dto.ResetPasswordRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.TripExpenseRepository;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.AiRateLimitInterceptor;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CaptchaService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import com.travel.planner.security.JwtUtil;
import com.travel.planner.service.ChatClientFactory;
import com.travel.planner.service.DestinationService;
import com.travel.planner.service.KnowledgeService;
import com.travel.planner.service.TravelPostService;
import com.travel.planner.service.TripExpenseService;
import com.travel.planner.tools.TicketTools;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuditFixesRegressionTest {

    @Test
    void statelessCallWithFailoverDoesNotPolluteSharedChatMemory() {
        var memory = MessageWindowChatMemory.builder().maxMessages(20).build();
        AtomicInteger callCount = new AtomicInteger();
        ChatModel fakeCloud = prompt -> {
            callCount.incrementAndGet();
            // 仅包含系统提示词 + 当前用户消息，不包含历史其他用户的对话记忆
            assertEquals(2, prompt.getInstructions().size(), "stateless call must not inherit prior messages");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok-" + callCount.get()))));
        };
        ChatClientFactory factory = new ChatClientFactory(fakeCloud, fakeCloud, memory, "sk-test", "qwen", true, 60000);
        assertEquals("ok-1", factory.callWithFailover("auto", c -> c.prompt().user("userA-secret-trip").call().content()));
        assertEquals("ok-2", factory.callWithFailover("auto", c -> c.prompt().user("userB-trip").call().content()));
        assertTrue(memory.get("default").isEmpty());
    }

    @Test
    void downloadPublicImageBlocksSsrfTargets() {
        assertThrows(IllegalArgumentException.class, () -> TicketTools.downloadPublicImage("http://127.0.0.1/a.jpg", 1024 * 1024));
        assertThrows(IllegalArgumentException.class, () -> TicketTools.downloadPublicImage("http://169.254.169.254/latest/meta-data/", 1024 * 1024));
        assertThrows(IllegalArgumentException.class, () -> TicketTools.downloadPublicImage("file:///etc/passwd", 1024 * 1024));
        assertThrows(IllegalArgumentException.class, () -> TicketTools.downloadPublicImage("https://user:pass@example.com/a.jpg", 1024 * 1024));
    }

    @Test
    void adminAiAuditScanIsStrictlyReadOnly() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UserRepository users = mock(UserRepository.class);
        CurrentUser currentUser = mock(CurrentUser.class);
        when(currentUser.username()).thenReturn(Optional.of("admin"));
        when(users.findByUsername("admin")).thenReturn(Optional.of(new AppUser(1L, "admin", "h", "ADMIN")));
        when(jdbc.queryForList(contains("FROM travel_post p"))).thenReturn(List.of(Map.of(
                "id", "p1",
                "title", "避坑提醒：警惕诈骗和黄牛",
                "destination", "杭州",
                "content", "景区门口不要相信低价票",
                "visibility", "PUBLIC",
                "authorUsername", "alice",
                "authorRole", "USER",
                "authorStatus", "ACTIVE"
        )));
        when(jdbc.queryForList(contains("FROM travel_post_comment c"))).thenReturn(List.of(Map.of(
                "id", "c1",
                "postId", "p1",
                "postTitle", "避坑提醒",
                "content", "防诈骗说得太对了",
                "authorUsername", "bob",
                "authorRole", "USER",
                "authorName", "Bob"
        )));

        AdminController ctrl = new AdminController(jdbc, currentUser, users,
                mock(DestinationService.class), mock(KnowledgeService.class), new ObjectMapper());
        Map<String, Object> result = ctrl.aiAuditScan(Map.of());

        assertEquals(1, result.get("highCount"));
        assertEquals(1, result.get("flaggedCommentCount"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(jdbc, never()).update(anyString());
    }

    @Test
    void pageResponseComputesTotalPagesCorrectly() {
        assertEquals(0, PageResponse.of(List.of(), 1, 12, 0).totalPages());
        assertEquals(1, PageResponse.of(List.of("a"), 1, 12, 12).totalPages());
        PageResponse<String> p = PageResponse.of(List.of("a"), 1, 12, 13);
        assertEquals(2, p.totalPages());
        assertTrue(p.hasMore());
        assertEquals(3, PageResponse.of(List.of("a"), 1, 12, 25).totalPages());
    }

    @Test
    void aiRateLimiterCoversGenerateAndReviseAndIgnoresSpoofedXff() throws Exception {
        AiRateLimitInterceptor interceptor = new AiRateLimitInterceptor();
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/trips/generate");
            req.setRemoteAddr("198.51.100.1");
            req.addHeader("X-Forwarded-For", "203.0.113." + i);
            assertTrue(interceptor.preHandle(req, new MockHttpServletResponse(), new Object()));
        }
        MockHttpServletRequest blocked = new MockHttpServletRequest("POST", "/api/trips/t1/revise");
        blocked.setRemoteAddr("198.51.100.1");
        blocked.addHeader("X-Forwarded-For", "203.0.113.99");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(blocked, resp, new Object()));
        assertEquals(429, resp.getStatus());
    }

    @Test
    void destinationControllerFallsBackToDbWhenPresetMissing() throws Exception {
        DestinationService svc = mock(DestinationService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        DestinationDetailVO custom = new DestinationDetailVO(
                "harbin", "哈尔滨", "冰城漫游", "冬季冰雪之城", "自然风光", "img/banner-hero.jpg",
                "12-2月", "3-4天", 2200, List.of(), List.of());
        when(svc.getCityDetail("harbin")).thenThrow(new ResourceNotFoundException("not preset"));
        when(jdbc.queryForList(anyString(), eq("harbin"))).thenReturn(List.of(Map.of(
                "subtitle", "冬季冰雪之城",
                "tag", "自然风光",
                "cover_url", "img/banner-hero.jpg",
                "budget_per_person", 2200,
                "detail_json", mapper.writeValueAsString(custom),
                "is_active", true
        )));

        DestinationController ctrl = new DestinationController(svc, jdbc, mapper);
        DestinationDetailVO actual = ctrl.detail("harbin");
        assertEquals("harbin", actual.cityCode());
        assertEquals("哈尔滨", actual.name());
    }

    @Test
    void tripExpenseServiceDoesNotDoubleMultiplyBudgetEstimate() {
        TripExpenseRepository expRepo = mock(TripExpenseRepository.class);
        TripRepository tripRepo = mock(TripRepository.class);
        CurrentUser current = mock(CurrentUser.class);
        AuthService auth = mock(AuthService.class);
        when(current.username()).thenReturn(Optional.of("alice"));
        when(auth.userId("alice")).thenReturn(1L);
        when(expRepo.claimInitialization("t1")).thenReturn(false);
        when(expRepo.listByTrip("t1", 1L)).thenReturn(List.of());
        TripPlan plan = new TripPlan("杭州游", "杭州", 2, "2人", 4200.0, "摘要",
                List.of(), null, List.of(), false, List.of(), null, null, true, "适中", List.of());
        when(tripRepo.findOwned("t1", 1L)).thenReturn(Optional.of(plan));

        TripExpenseService svc = new TripExpenseService(expRepo, tripRepo, current, auth);
        var ledger = svc.getLedger("t1");
        assertEquals(4200.0, ledger.plannedBudget());
    }

    @Test
    void postServiceRejectsUnsafeImagesAndPrivateCommentLikeIdor() {
        assertThrows(IllegalArgumentException.class, () ->
                TravelPostService.validateImages(List.of("javascript:alert(1)")));
        assertThrows(IllegalArgumentException.class, () ->
                TravelPostService.validateImages(List.of("data:image/svg+xml;base64,PHN2Zz4=")));
        assertThrows(IllegalArgumentException.class, () ->
                TravelPostService.validateImages(List.of("img/../secret.png")));
        assertEquals(List.of("https://example.com/a.jpg", "img/dest-hangzhou.jpg"),
                TravelPostService.validateImages(List.of("https://example.com/a.jpg", "img/dest-hangzhou.jpg")));

        TravelPostRepository postRepo = mock(TravelPostRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(new AppUser(2L, "bob", "h", "USER")));
        when(postRepo.findPostAccessByCommentId("cmt-1"))
                .thenReturn(Optional.of(new TravelPostRepository.CommentPostAccess("PRIVATE", 1L)));

        TravelPostService svc = new TravelPostService(postRepo, mock(TripRepository.class), null, userRepo);
        assertThrows(ForbiddenException.class, () -> svc.toggleCommentLike("cmt-1", "bob"));
        verify(postRepo, never()).toggleCommentLike(anyString(), anyLong());
    }

    @Test
    void resetPasswordBumpsTokenVersionAndInvalidatesOldSession() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        AppUser alice = new AppUser(1L, "alice", encoder.encode("oldpass"), "USER", "城市?", encoder.encode("hangzhou"));
        UserRepository userRepo = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CaptchaService captcha = mock(CaptchaService.class);
        JwtUtil jwt = new JwtUtil("custom-strong-test-secret-key-32-bytes-minimum", 3600_000L);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(alice));

        AuthService auth = new AuthService(userRepo, jwt, captcha, jdbc);
        String oldToken = jwt.generate("alice", "USER", 0);
        auth.registerSession("alice", oldToken);
        assertTrue(auth.isSessionActive("alice", oldToken));

        auth.resetPassword(new ResetPasswordRequest("alice", "hangzhou", "newpass1", "newpass1", "cid", "code"));
        assertFalse(auth.isSessionActive("alice", oldToken));
        verify(jdbc).update(contains("token_version = COALESCE(token_version, 0) + 1"), eq("alice"));
    }
}
