package com.travel.planner.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.service.AmapService;
import com.travel.planner.service.ChatClientFactory;
import com.travel.planner.service.MediaStorageService;
import com.travel.planner.tools.TicketTools;
import com.travel.planner.tools.ToolRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/**
 * 辅助信息接口：天气 / 地理编码 / 模型与服务状态（前端展示用，不经过 LLM）。
 * <p>
 * 请求链路位置：选定目的地后调用 weather 与 geo 填充天气卡片、解析地图坐标；
 * 三类请求均直连 AmapService / ToolRegistry，绕开对话与行程生成链路。
 */
@RestController
@RequestMapping("/api")
public class InfoController {

    private static final int MAX_POI_CACHE_FILES = 500;
    private static final int MAX_POI_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final HttpClient SHARED_HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final AmapService amapService;
    private final ToolRegistry toolRegistry;
    private final ChatClientFactory chatClientFactory;
    private final ObjectMapper objectMapper;
    private MediaStorageService mediaStorageService;

    public InfoController(AmapService amapService, ToolRegistry toolRegistry,
                          ChatClientFactory chatClientFactory, ObjectMapper objectMapper) {
        this.amapService = amapService;
        this.toolRegistry = toolRegistry;
        this.chatClientFactory = chatClientFactory;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMediaStorageService(MediaStorageService mediaStorageService) {
        this.mediaStorageService = mediaStorageService;
    }

    /**
     * 查询城市实时天气。
     * <p>
     * GET /api/weather?city=xxx：前端在目的地确定后自动调用一次，结果渲染到天气卡片。
     *
     * @param city 城市名称
     * @return 高德生活天气接口的字段映射（ lives 等）
     * @throws IllegalStateException 高德 Key 未配置或接口返回异常时抛出，
     *                               由 GlobalExceptionHandler 转成 400 给前端提示
     */
    @GetMapping("/weather")
    public Map<String, Object> weather(@RequestParam String city) {
        return amapService.weatherInfo(city);
    }

    /**
     * 地址地理编码：把文字地址换算为经纬度。
     * <p>
     * GET /api/geo?address=xxx：前端展示地图定位前调用，取回坐标点。
     *
     * @param address 待解析的地址文本
     * @return 含经纬度等信息的映射
     * @throws IllegalArgumentException 地址无法解析时抛出，由 GlobalExceptionHandler 转成 400
     */
    @GetMapping("/geo")
    public Map<String, Object> geo(@RequestParam String address) {
        try {
            Map<String, Object> res = amapService.geocode(address);
            res.putIfAbsent("found", true);
            return res;
        } catch (Exception ex) {
            return Map.of(
                    "found", false,
                    "address", address == null ? "" : address,
                    "message", ex.getMessage() == null ? "地址解析失败" : ex.getMessage()
            );
        }
    }

    /**
     * 返回服务可用性状态，供前端初始化界面。
     * <p>
     * GET /api/status：页面加载时调用，显示各项能力的可用/不可用结论。
     * 只暴露业务可用性结论，不回传模型/工具内部清单，减少实现细节外泄（B9）。
     * 模型下拉框由前端固定渲染（qwen / ollama），不依赖本接口。
     *
     * @return amapConfigured（高德 Key 是否已配置）、mcpEnabled（是否装配到 MCP 工具），
     *         均为布尔可用性结论
     */
    @GetMapping({"/poi-image", "/info/poi-image"})
    public Map<String, Object> poiImage(@RequestParam String keyword) {
        String q = keyword == null ? "" : keyword.trim();
        if (q.isEmpty()) return Map.of("url", "");
        try {
            String hash = TicketTools.sha256Prefix16(q);
            java.nio.file.Path rootDir = java.nio.file.Files.exists(java.nio.file.Path.of("frontend", "public"))
                    ? java.nio.file.Path.of("frontend", "public")
                    : java.nio.file.Path.of("..", "frontend", "public");
            java.nio.file.Path dir = rootDir.resolve("img").resolve("poi");
            java.nio.file.Path cached = dir.resolve("scenic-" + hash + ".jpg");
            if (java.nio.file.Files.exists(cached) && java.nio.file.Files.size(cached) > 1024) {
                return Map.of("url", "img/poi/scenic-" + hash + ".jpg", "source", "local-cache");
            }
            String imgUrl = "";
            String source = "";
            // 1. 优先从百度百科获取对应地点的真实风景图（中国大陆网络直连）
            try {
                String baikeUrl = "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key="
                        + java.net.URLEncoder.encode(q, java.nio.charset.StandardCharsets.UTF_8) + "&bk_length=300";
                java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(baikeUrl))
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .timeout(Duration.ofSeconds(4)).GET().build();
                java.net.http.HttpResponse<String> resp = SHARED_HTTP.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200 && resp.body() != null) {
                    com.fasterxml.jackson.databind.JsonNode root = objectMapper.readTree(resp.body());
                    String candidate = root.path("image").asText("");
                    if (!candidate.isBlank() && candidate.startsWith("http")) {
                        imgUrl = candidate;
                        source = "baike";
                    }
                }
            } catch (Exception ignored) {
            }
            // 2. 兜底：必应中国图片搜索（cn.bing.com，中国大陆网络直连）
            if (imgUrl.isBlank()) {
                try {
                    String bingUrl = "https://cn.bing.com/images/search?q="
                            + java.net.URLEncoder.encode(q + " 风景", java.nio.charset.StandardCharsets.UTF_8) + "&first=1";
                    java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(bingUrl))
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                            .timeout(Duration.ofSeconds(5)).GET().build();
                    java.net.http.HttpResponse<String> resp = SHARED_HTTP.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() == 200 && resp.body() != null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("murl&quot;:&quot;(https?://[^&]+?)&quot;")
                                .matcher(resp.body());
                        if (m.find()) {
                            imgUrl = m.group(1);
                            source = "bing-cn";
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (imgUrl.isBlank()) return Map.of("url", "");
            // 3. 安全下载并校验（逐跳 SSRF 检查 + 流式 5MB 限容 + 防解压炸弹），统一交由 MediaStorageService 原子落盘
            try {
                byte[] imgBytes = TicketTools.downloadPublicImage(imgUrl, MAX_POI_IMAGE_BYTES);
                if (mediaStorageService != null) {
                    Map<String, Object> stored = mediaStorageService.storeImageBytes(imgBytes);
                    return Map.of("url", String.valueOf(stored.get("url")), "source", source);
                }
                java.nio.file.Files.createDirectories(dir);
                try (var stream = java.nio.file.Files.list(dir)) {
                    if (stream.count() >= MAX_POI_CACHE_FILES) {
                        return Map.of("url", "");
                    }
                }
                java.nio.file.Path tmp = java.nio.file.Files.createTempFile(dir, "scenic-", ".tmp");
                try {
                    java.nio.file.Files.write(tmp, imgBytes);
                    java.nio.file.Files.move(tmp, cached, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    java.nio.file.Files.deleteIfExists(tmp);
                }
                return Map.of("url", "img/poi/scenic-" + hash + ".jpg", "source", source);
            } catch (Exception ignored) {
            }
        } catch (Exception ignored) {
        }
        return Map.of("url", "");
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        boolean aiReady = chatClientFactory.isCloudConfigured()
                || "ollama".equalsIgnoreCase(chatClientFactory.currentActiveModel());
        return Map.of(
                "aiReady", aiReady,
                "amapConfigured", amapService.isConfigured());
    }
}
