package com.travel.planner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.TripExpenseRepository;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CaptchaService;
import com.travel.planner.security.JwtUtil;
import com.travel.planner.service.AdminAuditService;
import com.travel.planner.service.ContentModerationService;
import com.travel.planner.service.MediaStorageService;
import com.travel.planner.service.RouteOptimizationService;
import com.travel.planner.service.TripExpenseService;
import com.travel.planner.service.WorkspaceDraftStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FullStackUpgradeRegressionTest {

    @Test
    void contentModerationBlocksHighRiskAndAllowsNormalText() {
        ContentModerationService svc = new ContentModerationService();
        assertThrows(IllegalArgumentException.class, () -> svc.assertNoHighRisk("推荐网赌平台", "正文"));
        assertDoesNotThrow(() -> svc.assertNoHighRisk("杭州西湖三日游", "灵隐寺早上人少，龙井村喝茶很惬意。"));
    }

    @Test
    void adminAuditServiceRecordsAndQueries() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdminAuditService svc = new AdminAuditService(jdbc, new ObjectMapper());
        svc.record("admin", "POST_HIDE", "POST", "p-1", "违规引流", Map.of("visibility", "PRIVATE"));
        verify(jdbc).update(contains("INSERT INTO admin_audit_log"),
                eq("admin"), eq("POST_HIDE"), eq("POST"), eq("p-1"), eq("违规引流"), contains("PRIVATE"));
    }

    @Test
    void mediaStorageReencodesValidPngAndBlocksInvalidOrTraversal(@TempDir Path tempDir) throws Exception {
        MediaStorageService svc = new MediaStorageService(tempDir.toString());
        BufferedImage img = new BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 120, 80);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);

        MockMultipartFile file = new MockMultipartFile("file", "photo.png", "image/png", baos.toByteArray());
        Map<String, Object> uploaded = svc.upload(file);
        String url = String.valueOf(uploaded.get("url"));
        assertTrue(MediaStorageService.isSafeMediaUrl(url));
        String filename = String.valueOf(uploaded.get("filename"));
        byte[] loaded = svc.load(filename);
        assertTrue(loaded.length > 0);

        MockMultipartFile bad = new MockMultipartFile("file", "evil.jpg", "image/jpeg", "not-an-image".getBytes());
        assertThrows(IllegalArgumentException.class, () -> svc.upload(bad));
        assertThrows(IllegalArgumentException.class, () -> svc.load("../secret.jpg"));
    }

    @Test
    void routeOptimizationShortensZigzagDayOrder() {
        // 故意打乱经纬度：A(0,0) -> C(0,2) -> B(0,1) -> D(0,3)
        TripPlan.Item a = new TripPlan.Item("09:00-10:00", "景点", "A", "", "A", 0.0, "", "generated", null, "1", 120.00, 30.00, 60);
        TripPlan.Item c = new TripPlan.Item("10:30-11:30", "景点", "C", "", "C", 0.0, "", "generated", null, "2", 120.20, 30.00, 60);
        TripPlan.Item b = new TripPlan.Item("12:00-13:00", "景点", "B", "", "B", 0.0, "", "generated", null, "3", 120.10, 30.00, 60);
        TripPlan.Item d = new TripPlan.Item("14:00-15:00", "景点", "D", "", "D", 0.0, "", "generated", null, "4", 120.30, 30.00, 60);

        var res = RouteOptimizationService.optimizeDayItems(List.of(a, c, b, d));
        assertTrue(res.reordered());
        assertTrue(res.afterKm() < res.beforeKm());
        assertEquals(List.of("A", "B", "C", "D"), res.items().stream().map(TripPlan.Item::title).toList());
        assertEquals("10:30-11:30", res.items().get(1).time());
    }

    @Test
    void computeSettlementsCalculatesMinimalExactTransfers() {
        TripExpenseRepository.ExpenseRow e1 = new TripExpenseRepository.ExpenseRow(
                "1", "t", 1L, 1, "", "餐饮美食", "晚餐", new BigDecimal("300.00"), "",
                null, null, "小王", "小王,小李,小张");
        var settlements = TripExpenseService.computeSettlements(List.of(e1));
        assertEquals(2, settlements.size());
        assertEquals(new BigDecimal("100.00"), settlements.get(0).amount());
        assertEquals(new BigDecimal("100.00"), settlements.get(1).amount());
        assertTrue(settlements.stream().allMatch(s -> "小王".equals(s.to())));
    }

    @Test
    void changePasswordRotatesTokenAndDeleteAccountProtectsAdmin() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        AppUser alice = new AppUser(1L, "alice", encoder.encode("oldpass"), "USER", "q", encoder.encode("a"));
        AppUser admin = new AppUser(2L, "admin", encoder.encode("adminpass"), "ADMIN");
        UserRepository userRepo = mock(UserRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JwtUtil jwt = new JwtUtil("custom-strong-test-secret-key-32-bytes-minimum", 3600_000L);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(userRepo.findByUsername("admin")).thenReturn(Optional.of(admin));
        when(jdbc.query(contains("token_version"), any(org.springframework.jdbc.core.ResultSetExtractor.class), eq("alice")))
                .thenReturn(1);

        AuthService auth = new AuthService(userRepo, jwt, mock(CaptchaService.class), jdbc);
        String oldToken = jwt.generate("alice", "USER", 0);
        auth.registerSession("alice", oldToken);

        var resp = auth.changePassword("alice", "oldpass", "newpass123", "newpass123");
        assertNotNull(resp.token());
        assertNotEquals(oldToken, resp.token());
        assertFalse(auth.isSessionActive("alice", oldToken));
        assertTrue(auth.isSessionActive("alice", resp.token()));
        verify(jdbc).update(contains("token_version = COALESCE(token_version, 0) + 1"), eq("alice"));

        assertThrows(IllegalArgumentException.class, () -> auth.deleteAccount("admin", "adminpass"));
    }

    @Test
    void workspaceDraftStorePersistsAndRemoves() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WorkspaceDraftStore store = new WorkspaceDraftStore(50, jdbc, new ObjectMapper());
        TripPlan plan = new TripPlan("杭州游", "杭州", 2, "2人", 2000.0, "摘要", List.of(), null, List.of());

        var rec = store.put("dr-test", 1L, null, null, null, "conv-1", plan);
        assertEquals("conv-1", rec.conversationId());
        assertTrue(store.find("dr-test").isPresent());
        verify(jdbc).update(contains("INSERT INTO workspace_draft"),
                eq("dr-test"), eq(1L), eq("conv-1"), any(), any(), any(), contains("杭州游"));

        store.remove("dr-test");
        assertTrue(store.find("dr-test").isEmpty());
        verify(jdbc).update(contains("DELETE FROM workspace_draft"), eq("dr-test"));
    }

    @Test
    void globalExceptionHandlerMapsIllegalStateTo500WithoutLeakingMessage() {
        var handler = new com.travel.planner.controller.GlobalExceptionHandler();
        var resp = handler.illegalState(new IllegalStateException("internal jdbc secret detail"));
        assertEquals(500, resp.getStatusCode().value());
        assertEquals("INTERNAL_ERROR", resp.getBody().get("code"));
        assertFalse(String.valueOf(resp.getBody().get("message")).contains("secret"));
    }

    @Test
    void authRateLimiterCoversRegisterAndSecurityQuestion() throws Exception {
        var limiter = new com.travel.planner.security.AuthRateLimitInterceptor();
        for (int i = 0; i < 10; i++) {
            var req = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/auth/register");
            req.setRemoteAddr("198.51.100.42");
            assertTrue(limiter.preHandle(req, new org.springframework.mock.web.MockHttpServletResponse(), new Object()));
        }
        var blockedReg = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/auth/register");
        blockedReg.setRemoteAddr("198.51.100.42");
        var respReg = new org.springframework.mock.web.MockHttpServletResponse();
        assertFalse(limiter.preHandle(blockedReg, respReg, new Object()));
        assertEquals(429, respReg.getStatus());

        for (int i = 0; i < 10; i++) {
            var req = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/auth/security-question");
            req.setRemoteAddr("198.51.100.43");
            assertTrue(limiter.preHandle(req, new org.springframework.mock.web.MockHttpServletResponse(), new Object()));
        }
        var blockedSec = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/auth/security-question");
        blockedSec.setRemoteAddr("198.51.100.43");
        var respSec = new org.springframework.mock.web.MockHttpServletResponse();
        assertFalse(limiter.preHandle(blockedSec, respSec, new Object()));
        assertEquals(429, respSec.getStatus());
    }

    @Test
    void chatServiceDetectLoopWorksOnLongWindowInConstantTime() {
        String prefix = "A".repeat(6000) + "\n";
        String repeatedLine = "这是一个重复出现的行程推荐长句子示例内容\n";
        String full = prefix + repeatedLine.repeat(3);
        int cut = com.travel.planner.service.ChatService.detectLoopStopLength(full);
        assertTrue(cut >= 6000, "cut offset must be mapped back to full string coordinates: " + cut);
    }

    @Test
    void infoControllerStatusHidesInternalModelDetails() {
        var amap = mock(com.travel.planner.service.AmapService.class);
        var factory = mock(com.travel.planner.service.ChatClientFactory.class);
        var registry = mock(com.travel.planner.tools.ToolRegistry.class);
        when(amap.isConfigured()).thenReturn(true);
        when(factory.isCloudConfigured()).thenReturn(true);
        when(factory.currentActiveModel()).thenReturn("qwen");

        var controller = new com.travel.planner.controller.InfoController(amap, registry, factory, new ObjectMapper());
        Map<String, Object> status = controller.status();
        assertEquals(Boolean.TRUE, status.get("aiReady"));
        assertEquals(Boolean.TRUE, status.get("amapConfigured"));
        assertFalse(status.containsKey("cloudConfigured"));
        assertFalse(status.containsKey("activeModel"));
        assertFalse(status.containsKey("mcpEnabled"));
    }
}
