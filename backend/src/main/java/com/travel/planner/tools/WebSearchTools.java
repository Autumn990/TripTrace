package com.travel.planner.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用旅游目的地联网搜索工具（知识库未命中时由大模型调用或对话流水线补充检索）。
 * 采用 Wikivoyage（中文旅行导游）与 Wikipedia 官方开放 API，无需模拟浏览器或触发反爬验证。
 */
@Component
public class WebSearchTools {

    private static final Logger log = LoggerFactory.getLogger(WebSearchTools.class);
    private static final String USER_AGENT = "AiTravelPlanner/1.0 (https://github.com/Autumn990/ai-travel-planner)";
    private static final Pattern PLACE_PATTERN = Pattern.compile("(?:去|到|想游|游玩|游览|前往|规划|想去)([\\u4e00-\\u9fa5A-Za-z]{2,8})");

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private com.travel.planner.service.MediaStorageService mediaStorageService;

    public WebSearchTools() {
        this(new ObjectMapper());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WebSearchTools(ObjectMapper mapper) {
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMediaStorageService(com.travel.planner.service.MediaStorageService mediaStorageService) {
        this.mediaStorageService = mediaStorageService;
    }

    @Tool(name = "search_travel_web", description = "当本地知识库未匹配到目的地或攻略时，根据用户问题联网搜索旅游目的地概况、热门区域、美食与交通贴士。")
    public String searchTravelWeb(@ToolParam(description = "目的地或旅游问题，如：日本、东京自由行、大理") String query) {
        String summary = searchSummary(query);
        if (summary.isBlank()) {
            return "未在公开旅游百科中检索到更多结果，请直接基于通用旅游知识为用户提供清晰规划。";
        }
        return summary;
    }

    /**
     * 供服务层内部调用的简洁联网搜索（失败或无结果时静默返回空串，绝不阻塞对话）。
     */
    public String searchSummary(String rawQuery) {
        String keyword = extractSearchTerm(rawQuery);
        if (keyword.isBlank()) {
            return "";
        }
        try {
            String wv = queryMediaWiki("https://zh.wikivoyage.org/w/api.php", keyword, 900);
            if (!wv.isBlank()) {
                return wv;
            }
            String wp = queryMediaWiki("https://zh.wikipedia.org/w/api.php", keyword, 650);
            if (!wp.isBlank()) {
                return wp;
            }
        } catch (Exception e) {
            log.debug("联网补充搜索 [{}] 失败，已降级: {}", keyword, e.getMessage());
        }
        return "";
    }

    private String queryMediaWiki(String endpoint, String keyword, int maxChars) throws Exception {
        String encoded = URLEncoder.encode(keyword, StandardCharsets.UTF_8);
        String searchUrl = endpoint + "?action=query&list=search&srsearch=" + encoded
                + "&srlimit=3&format=json&utf8=1";
        JsonNode searchRoot = getJson(searchUrl);
        if (searchRoot == null) {
            return "";
        }
        JsonNode hits = searchRoot.path("query").path("search");
        if (!hits.isArray() || hits.isEmpty()) {
            return "";
        }
        // 优先选择标题恰好匹配或最简短相关的词条
        String bestTitle = hits.get(0).path("title").asText("");
        for (JsonNode hit : hits) {
            String t = hit.path("title").asText("");
            if (t.equalsIgnoreCase(keyword)) {
                bestTitle = t;
                break;
            }
        }
        if (bestTitle.isBlank()) {
            return "";
        }

        String extractUrl = endpoint + "?action=query&prop=extracts&explaintext=true&exchars=" + maxChars
                + "&titles=" + URLEncoder.encode(bestTitle, StandardCharsets.UTF_8)
                + "&format=json&utf8=1";
        JsonNode extractRoot = getJson(extractUrl);
        if (extractRoot == null) {
            return "";
        }
        JsonNode pages = extractRoot.path("query").path("pages");
        Iterator<JsonNode> it = pages.elements();
        if (!it.hasNext()) {
            return "";
        }
        String extract = it.next().path("extract").asText("").trim();
        if (extract.isBlank()) {
            return "";
        }
        // 折叠过多空行并整理 Wiki 标题标记，控制单段长度避免撑爆上下文
        String cleaned = extract.replaceAll("={2,}\\s*([^=]+?)\\s*={2,}", "【$1】")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        if (cleaned.length() > maxChars) {
            cleaned = cleaned.substring(0, maxChars) + "...";
        }
        return bestTitle + "（在线百科参考）：\n" + cleaned;
    }

    @Tool(name = "fetch_scenic_image", description = "根据目的地或景点名称联网检索并下载对应的真实风景图片，返回可直接嵌入行程的 Markdown 图片链接。输入如：庐山、西湖、张家界")
    public String fetchScenicImage(@ToolParam(description = "目的地或景点名称，如：庐山") String location) {
        if (location == null || location.isBlank()) {
            return "未提供目的地名称，无法获取图片。";
        }
        String q = location.trim();
        String imgUrl = "";
        try {
            // 1. 优先从百度百科开放接口获取对应地点的真实风景图（中国大陆网络直连稳定）
            String baikeUrl = "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi?scope=103&format=json&appid=379020&bk_key="
                    + URLEncoder.encode(q, StandardCharsets.UTF_8) + "&bk_length=300";
            JsonNode baikeRoot = getJson(baikeUrl);
            if (baikeRoot != null) {
                String candidate = baikeRoot.path("image").asText("");
                if (!candidate.isBlank() && candidate.startsWith("http")) {
                    imgUrl = candidate;
                }
            }
            // 2. 若百科未命中，使用必应中国图片搜索（cn.bing.com，中国大陆可直连）
            if (imgUrl.isBlank()) {
                String bingUrl = "https://cn.bing.com/images/search?q="
                        + URLEncoder.encode(q + " 风景", StandardCharsets.UTF_8) + "&first=1";
                HttpRequest bingReq = HttpRequest.newBuilder(URI.create(bingUrl))
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();
                HttpResponse<String> bingResp = httpClient.send(bingReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (bingResp.statusCode() >= 200 && bingResp.statusCode() < 300 && bingResp.body() != null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("murl&quot;:&quot;(https?://[^&]+?)&quot;")
                            .matcher(bingResp.body());
                    if (m.find()) {
                        imgUrl = m.group(1);
                    }
                }
            }
            if (imgUrl.isBlank()) {
                return "暂未检索到「" + q + "」对应的公开风景图片。";
            }
            // 3. 安全下载并缓存到本地静态目录（逐跳 SSRF 校验 + 5MB 流式限容 + 图片格式校验）
            byte[] imgBytes;
            try {
                imgBytes = TicketTools.downloadPublicImage(imgUrl, 5 * 1024 * 1024);
            } catch (Exception e) {
                return "检索「" + q + "」图片未通过安全或格式校验。";
            }
            String finalUrl;
            try {
                if (mediaStorageService != null) {
                    var stored = mediaStorageService.storeImageBytes(imgBytes);
                    finalUrl = String.valueOf(stored.get("url"));
                } else {
                    String hash = TicketTools.sha256Prefix16(q);
                    java.nio.file.Path dir = java.nio.file.Path.of("frontend", "public", "img", "poi");
                    java.nio.file.Files.createDirectories(dir);
                    try (var stream = java.nio.file.Files.list(dir)) {
                        if (stream.count() >= 500) {
                            return "暂未保存更多「" + q + "」本地风景缓存图片。";
                        }
                    }
                    java.nio.file.Path target = dir.resolve("scenic-" + hash + ".jpg");
                    java.nio.file.Path tmp = java.nio.file.Files.createTempFile(dir, "scenic-", ".tmp");
                    try {
                        java.nio.file.Files.write(tmp, imgBytes);
                        java.nio.file.Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        java.nio.file.Files.deleteIfExists(tmp);
                    }
                    finalUrl = "img/poi/scenic-" + hash + ".jpg";
                }
            } catch (Exception e) {
                return "缓存「" + q + "」风景图片失败：" + e.getMessage();
            }
            return "已获取「" + q + "」对应风景图，请在行程规划中直接嵌入：![" + q + "风景](" + finalUrl + ")";
        } catch (Exception e) {
            return "检索「" + q + "」图片失败：" + e.getMessage();
        }
    }

    private JsonNode getJson(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", USER_AGENT)
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300 || resp.body() == null || resp.body().isBlank()) {
            return null;
        }
        return mapper.readTree(resp.body());
    }

    /** 从口语提问中抽取核心搜索词（如 "去日本" -> "日本"，"想去大理玩3天" -> "大理"）。 */
    public static String extractSearchTerm(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        String s = rawQuery.trim();
        Matcher m = PLACE_PATTERN.matcher(s);
        if (m.find()) {
            String candidate = m.group(1)
                    .replaceAll("(旅游|游玩|自由行|攻略|规划|行程|几天|玩几天|看看)$", "")
                    .trim();
            if (candidate.length() >= 2 && !isNoiseWord(candidate)) {
                return candidate;
            }
        }
        String stripped = s.replaceAll("^(请|帮我|我想|我要|想要|想去|去|到|计划|推荐|安排)+", "")
                .replaceAll("(旅游攻略|自由行攻略|旅游|攻略|行程规划|路线规划|规划|安排|几天|三日游|两日游|一日游|怎么玩|推荐|吗|呢|啊|吧|[？?！!。，,])+$", "")
                .trim();
        if (stripped.length() >= 2 && stripped.length() <= 24 && !isNoiseWord(stripped)) {
            return stripped;
        }
        return s.length() <= 24 ? s : s.substring(0, 24);
    }

    private static boolean isNoiseWord(String w) {
        return java.util.Set.of("你好", "您好", "旅游", "游玩", "行程", "攻略", "规划", "天气", "推荐", "什么", "哪里").contains(w);
    }
}
