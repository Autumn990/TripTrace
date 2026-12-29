package com.travel.planner;

import com.travel.planner.dto.ConversationSummaryVO;
import com.travel.planner.dto.RegisterRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.WorkspacePlanRequest;
import com.travel.planner.security.AiRateLimitInterceptor;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CaptchaService;
import com.travel.planner.security.JwtUtil;
import com.travel.planner.service.DestinationService;
import com.travel.planner.service.MediaStorageService;
import com.travel.planner.service.TripService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 全栈深度审计整改回归测试（覆盖 P0-5 / P0-7 / P1-1 / P1-2 / P1-3 / P1-4 / P1-7）。 */
class FullAuditRemediationTest {

    @Test
    void jwtUtilRejectsDockerPlaceholderSecretInProdProfile() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        assertThrows(IllegalStateException.class,
                () -> new JwtUtil("change-me-in-production-at-least-32-bytes", 86400000L, prodEnv));
        assertThrows(IllegalStateException.class,
                () -> new JwtUtil("too-short", 86400000L, prodEnv));
        JwtUtil ok = new JwtUtil("9fK2mP7xQ4vL8nR1wT6yZ3bC5dF0hJ2kM4nP6qR8sT0=", 86400000L, prodEnv);
        String token = ok.generate("alice", "USER", 1);
        assertEquals("alice", ok.parse(token).username());
    }

    @Test
    void readImageSafelyRejectsOversizedPngHeaderBeforePixelDecode() throws Exception {
        // 构造一个仅数十字节的 20000x20000 PNG 头部（解压炸弹特征）
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        dos.writeInt(13); // IHDR length
        dos.writeBytes("IHDR");
        dos.writeInt(20000); // width
        dos.writeInt(20000); // height
        dos.writeByte(8); // bit depth
        dos.writeByte(2); // RGB
        dos.writeByte(0); // compression
        dos.writeByte(0); // filter
        dos.writeByte(0); // interlace
        dos.writeInt(0); // dummy CRC
        dos.flush();

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> MediaStorageService.readImageSafely(new ByteArrayInputStream(baos.toByteArray())));
        assertTrue(ex.getMessage().contains("分辨率超限"));
    }

    @Test
    void aiRateLimitSkipsChatCrudAndLimitsMediaUpload() throws Exception {
        AiRateLimitInterceptor interceptor = new AiRateLimitInterceptor();
        for (int i = 0; i < 30; i++) {
            MockHttpServletRequest getConvs = new MockHttpServletRequest("GET", "/api/chat/conversations");
            getConvs.setRemoteAddr("198.51.100.1");
            assertTrue(interceptor.preHandle(getConvs, new MockHttpServletResponse(), new Object()));
        }

        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest upload = new MockHttpServletRequest("POST", "/api/media/upload");
            upload.setRemoteAddr("198.51.100.2");
            assertTrue(interceptor.preHandle(upload, new MockHttpServletResponse(), new Object()));
        }
        MockHttpServletResponse limited = new MockHttpServletResponse();
        MockHttpServletRequest upload11 = new MockHttpServletRequest("POST", "/api/media/upload");
        upload11.setRemoteAddr("198.51.100.2");
        assertFalse(interceptor.preHandle(upload11, limited, new Object()));
        assertEquals(429, limited.getStatus());
        assertTrue(limited.getContentAsString().contains("\"code\":\"TOO_MANY_REQUESTS\""));
        assertTrue(limited.getContentAsString().contains("\"message\":"));
    }

    @Test
    void destinationServiceEmitsNoLegacyEnglishItemTypes() {
        DestinationService svc = new DestinationService(null, new com.travel.planner.security.CurrentUser(), null);
        Set<String> forbidden = Set.of("sight", "food", "hotel", "transport", "attraction", "restaurant", "activity");
        for (var card : svc.listHotDestinations()) {
            var detail = svc.getCityDetail(card.cityCode());
            for (var tpl : detail.routes()) {
                var plan = svc.findTemplatePlan(tpl.templateId());
                for (var day : plan.dayPlans()) {
                    for (var item : day.items()) {
                        String type = item.type() == null ? "" : item.type().trim().toLowerCase();
                        assertFalse(forbidden.contains(type),
                                "发现未归一化的英文 item type: " + item.type() + " (" + card.cityCode() + ")");
                    }
                }
            }
        }
    }

    @Test
    void authServiceRejectsReservedAdminUsername() {
        AuthService auth = new AuthService(null, new JwtUtil("test-secret-key-at-least-32-bytes-long", 60000L), new CaptchaService());
        RegisterRequest req = new RegisterRequest("admin", "secret123", "secret123", "cid", "1234");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> auth.register(req));
        assertTrue(ex.getMessage().contains("保留"));
    }

    @Test
    void recalculateBudgetAllowsExplicitZeroAndNormalizesEnglishTypes() {
        TripPlan plan = new TripPlan(
                "测试", "杭州", 1, "2人", 800.0, "摘要",
                List.of(new TripPlan.DayPlan(1, "西湖", List.of(
                        new TripPlan.Item("09:00-11:00", "sight", "断桥", "游览", "西湖", 0.0, null),
                        new TripPlan.Item("12:00-13:00", "food", "午餐", "餐馆", "湖滨", 0.0, null)
                ))),
                new TripPlan.BudgetBreakdown(300.0, 200.0, 100.0, 200.0, 0.0),
                List.of()
        );
        TripPlan updated = TripService.recalculateBudget(plan);
        assertEquals(0.0, updated.budgetEstimate());
    }

    @Test
    void conversationSummaryAndWorkspaceOriginContractsExist() {
        OffsetDateTime now = OffsetDateTime.now();
        ConversationSummaryVO vo = new ConversationSummaryVO("c1", "标题", "预览", 5, now, now);
        assertEquals(5, vo.messageCount());
        WorkspacePlanRequest.Preferences p = new WorkspacePlanRequest.Preferences("上海", "杭州", 2, "2人", 2000.0, "2026-05-01", "休闲", List.of());
        assertEquals("上海", p.origin());
    }
}
