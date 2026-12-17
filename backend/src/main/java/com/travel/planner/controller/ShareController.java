package com.travel.planner.controller;

import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripShareVO;
import com.travel.planner.service.TripService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 行程分享（只读）：
 * - POST /api/trips/{id}/share（兼容 /api/trip/mine/{id}/share）生成 share_token
 * - DELETE /api/trips/{id}/share（兼容 /api/trip/mine/{id}/share）撤销令牌
 * - GET /api/share/{token} 免登录只读 JSON 契约（供前端重构页面渲染）
 * - GET /share/{token} 兼容旧版只读 HTML 页
 */
@RestController
public class ShareController {

    private final TripService tripService;

    public ShareController(TripService tripService) {
        this.tripService = tripService;
    }

    @PostMapping({"/api/trips/{id}/share", "/api/trip/mine/{id}/share"})
    public Map<String, Object> issue(@PathVariable String id) {
        String token = tripService.issueShare(id);
        return Map.of("token", token, "sharePath", "/share/" + token, "apiPath", "/api/share/" + token);
    }

    @DeleteMapping({"/api/trips/{id}/share", "/api/trip/mine/{id}/share"})
    public Map<String, Object> revoke(@PathVariable String id) {
        return Map.of("revoked", tripService.revokeShare(id));
    }

    /** 面向前后端分离的免登录只读分享 JSON 契约。 */
    @GetMapping("/api/share/{token}")
    public TripShareVO shareJson(@PathVariable String token) {
        TripPlan plan = tripService.getByShareToken(token);
        List<String> warnings = plan.warnings() == null ? List.of() : plan.warnings();
        return new TripShareVO(
                plan.title() == null ? "旅游行程" : plan.title(),
                plan.destination(),
                plan.days(),
                plan,
                warnings,
                Boolean.TRUE.equals(plan.degraded()));
    }

    /** 免登录只读分享页：转义全部动态内容，避免 XSS。 */
    @GetMapping(value = "/share/{token}", produces = MediaType.TEXT_HTML_VALUE)
    public String sharePage(@PathVariable String token) {
        TripPlan plan = tripService.getByShareToken(token);
        StringBuilder html = new StringBuilder();
        html.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(esc(plan.title() == null ? "旅游行程" : plan.title())).append("</title>")
                .append("<style>")
                .append("body{font-family:system-ui,-apple-system,'Segoe UI',sans-serif;color:#1a1a1a;background:#faf9f6;")
                .append("max-width:720px;margin:0 auto;padding:2rem 1.25rem;line-height:1.6}")
                .append("h1{font-size:1.6rem;margin:0 0 .5rem}h2{font-size:1.05rem;margin:1.5rem 0 .5rem;")
                .append("border-bottom:1px solid #ddd;padding-bottom:.3rem}")
                .append(".meta{color:#666;font-size:.9rem}.day{margin:1rem 0}.item{padding:.5rem 0;border-bottom:1px solid #eee}")
                .append(".t{font-variant-numeric:tabular-nums;color:#555;margin-right:.5rem}.risk{background:#fff3e0;")
                .append("border-left:3px solid #d84315;padding:.6rem .8rem;margin:1rem 0;font-size:.9rem}")
                .append("</style></head><body>");
        html.append("<h1>").append(esc(plan.title() == null ? "旅游行程" : plan.title())).append("</h1>");
        html.append("<p class=\"meta\">目的地 ").append(esc(plan.destination()))
                .append(" · ").append(plan.days() == null ? "-" : plan.days()).append(" 天</p>");
        if (plan.summary() != null && !plan.summary().isBlank()) {
            html.append("<p>").append(esc(plan.summary())).append("</p>");
        }
        if (Boolean.TRUE.equals(plan.degraded())) {
            html.append("<div class=\"risk\">此行程为生成异常的兜底内容，请勿直接作为正式行程使用。</div>");
        }
        if (plan.warnings() != null) {
            for (String w : plan.warnings()) {
                html.append("<div class=\"risk\">").append(esc(w)).append("</div>");
            }
        }
        if (plan.dayPlans() != null) {
            for (TripPlan.DayPlan day : plan.dayPlans()) {
                html.append("<h2>第 ").append(day.dayIndex() == null ? "?" : day.dayIndex())
                        .append(" 天").append(day.theme() == null ? "" : " · " + esc(day.theme())).append("</h2>");
                if (day.items() != null) {
                    for (TripPlan.Item item : day.items()) {
                        html.append("<div class=\"item\"><span class=\"t\">").append(esc(item.time() == null ? "" : item.time()))
                                .append("</span>").append(esc(item.title() == null ? "" : item.title()))
                                .append(item.description() == null ? "" : "<br>" + esc(item.description()))
                                .append("</div>");
                    }
                }
            }
        }
        html.append("<p class=\"meta\">本页为分享的只读行程，链接撤销后即失效。</p></body></html>");
        return html.toString();
    }

    /** HTML 转义，防止行程内容里的 &lt;script&gt; 等注入。 */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
