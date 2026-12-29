package com.travel.planner.tools;

import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * 票价/实时信息联网抓取工具（LLM Tool Calling）。
 * 通过搜索引擎与网页抓取获取门票价格、开放时间等实时信息。
 * <p>
 * 为 Agent 提供联网查证能力：search_ticket_info 抓取 Bing 中文搜索结果页获取门票价格与开放时间，
 * fetch_web_page 抓取任意公开攻略网页正文。对目标 URL 强制执行协议、端口与公网 IP 校验，
 * 并逐跳检查重定向目标，防止 SSRF 探测内网与云元数据服务。
 */
@Component
public class TicketTools {

    // 伪装桌面 Chrome UA：搜索引擎与多数攻略站会对默认 Java UA 返回验证页或直接拒绝
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";
    private static final int MAX_REDIRECTS = 3;
    private static final HttpClient SAFE_IMAGE_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /**
     * 安全下载公网图片：逐跳校验 SSRF（禁用自动重定向）+ 流式字节上限防 OOM + ImageIO 魔数校验。
     *
     * @param rawUrl   初始图片 URL
     * @param maxBytes 允许的最大字节数
     * @return 校验通过的合法图片字节
     */
    public static byte[] downloadPublicImage(String rawUrl, int maxBytes) throws IOException {
        URI currentUri = validatePublicHttpUrl(rawUrl);
        int limit = Math.max(1024, maxBytes);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpRequest req = HttpRequest.newBuilder(currentUri)
                    .header("User-Agent", USER_AGENT)
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            HttpResponse<InputStream> resp;
            try {
                resp = SAFE_IMAGE_CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("图片下载被中断", e);
            }
            int status = resp.statusCode();
            try (InputStream in = resp.body()) {
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (hop == MAX_REDIRECTS) {
                        throw new IOException("图片重定向次数过多");
                    }
                    String location = resp.headers().firstValue("Location").orElse("");
                    if (location.isBlank()) {
                        throw new IOException("图片重定向缺少目标地址");
                    }
                    currentUri = validatePublicHttpUrl(currentUri.resolve(location.trim()).toString());
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new IOException("HTTP " + status);
                }
                long contentLen = resp.headers().firstValueAsLong("Content-Length").orElse(-1L);
                if (contentLen > limit) {
                    throw new IOException("图片体积超出上限");
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int read;
                int total = 0;
                while ((read = in.read(buf)) != -1) {
                    total += read;
                    if (total > limit) {
                        throw new IOException("图片体积超出上限");
                    }
                    baos.write(buf, 0, read);
                }
                byte[] bytes = baos.toByteArray();
                if (bytes.length <= 1024) {
                    throw new IOException("图片内容过小");
                }
                if (com.travel.planner.service.MediaStorageService.readImageSafely(new ByteArrayInputStream(bytes)) == null) {
                    throw new IOException("下载内容不是合法图片格式");
                }
                return bytes;
            }
        }
        throw new IOException("图片下载失败");
    }

    /** 计算用于缓存文件名的 SHA-256 前 16 位十六进制摘要（避免 hashCode 碰撞）。 */
    public static String sha256Prefix16(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 门票信息联网搜索：把关键词拼进 Bing 搜索 URL 并抓取结果页正文（真实抓取，价格随页面时效变化）。
     *
     * @param keyword 搜索关键词，如「故宫博物院 门票价格」
     * @return 标题行 + 截断至 2000 字符的结果正文；无结果或异常时返回降级提示文本（不抛异常）
     */
    @Tool(name = "search_ticket_info", description = "联网搜索景点门票价格、开放时间等实时信息。输入查询关键词，如：故宫博物院 门票价格")
    public String searchTicketInfo(@ToolParam(description = "查询关键词，如：故宫博物院 门票") String keyword) {
        try {
            // setmkt/setlang 锁定 zh-CN 市场，提高国内景点信息的命中率
            String url = "https://www.bing.com/search?q=" + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                    + "&setmkt=zh-CN&setlang=zh-CN";
            String text = fetchAndExtract(url);
            if (text == null || text.isBlank()) {
                return "联网搜索暂无结果（网络受限或关键词太具体），请基于知识库内容回答并提示用户自行核实。";
            }
            return "「" + keyword + "」联网搜索结果（可能存在时效性，请谨慎采信）:\n"
                    + truncate(text, 2000);
        } catch (Exception e) {
            return "联网搜索失败: " + e.getMessage() + "。请基于知识库内容回答并提醒用户核实。";
        }
    }

    /**
     * 网页正文抓取：GET 指定公开 http(s) 页面，剥离标签后返回纯文本（用于读取攻略原文）。
     *
     * @param url 完整网页地址
     * @return 截断至 2500 字符的正文；为空或失败时返回提示文本（不抛异常）
     */
    @Tool(name = "fetch_web_page", description = "抓取指定公开网页的正文文本内容，用于读取旅游攻略页面。输入完整 http(s) URL")
    public String fetchWebPage(@ToolParam(description = "完整网页 URL，以 http(s):// 开头") String url) {
        try {
            String text = fetchAndExtract(url);
            if (text == null || text.isBlank()) {
                return "网页内容为空或抓取失败。";
            }
            return truncate(text, 2500);
        } catch (Exception e) {
            return "网页抓取失败: " + e.getMessage();
        }
    }

    /**
     * 校验 URL 为允许抓取的公网 HTTP(S) 地址，防止 SSRF 访问回环/内网/云元数据地址。
     *
     * @param rawUrl 待抓取地址
     * @return 校验通过的 URI
     * @throws IllegalArgumentException 非法协议、端口、内网主机或不可解析地址
     */
    public static URI validatePublicHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("URL 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("URL 格式不合法");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("仅允许抓取 http 或 https 协议的公开网页");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("URL 不允许包含认证凭据");
        }
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) {
            throw new IllegalArgumentException("仅允许访问标准 80/443 端口的公开网页");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL 缺少有效主机名");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost)
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")) {
            throw new IllegalArgumentException("禁止访问本地或内网主机");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析目标主机: " + host);
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("目标主机无可用网络地址");
        }
        for (InetAddress addr : addresses) {
            if (isBlockedAddress(addr)) {
                throw new IllegalArgumentException("禁止访问内网、回环或保留网段地址");
            }
        }
        return uri;
    }

    /** 判断 IP 地址是否属于回环、内网、链路本地、多播、CGNAT 或 IPv6 ULA 等禁止访问网段。 */
    static boolean isBlockedAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] raw = addr.getAddress();
        if (addr instanceof Inet4Address && raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 192.0.0.0/24, 198.18.0.0/15 (benchmark), 240.0.0.0/4 (reserved)
            if (b0 == 0 || (b0 == 100 && b1 >= 64 && b1 <= 127)
                    || (b0 == 198 && (b1 == 18 || b1 == 19))
                    || b0 >= 240) {
                return true;
            }
        } else if (addr instanceof Inet6Address && raw.length == 16) {
            int b0 = raw[0] & 0xFF;
            // fc00::/7 Unique Local Address
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    /**
     * 公共抓取实现：公网地址校验 + 禁用自动重定向并逐跳校验 + 8 秒超时 + 2MB 响应体上限。
     */
    private String fetchAndExtract(String url) throws IOException {
        URI currentUri = validatePublicHttpUrl(url);
        Connection.Response resp = null;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            resp = Jsoup.connect(currentUri.toString())
                    .userAgent(USER_AGENT)
                    .timeout(8000)
                    .maxBodySize(2 * 1024 * 1024)
                    .followRedirects(false)
                    .ignoreHttpErrors(true)
                    .execute();
            int status = resp.statusCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                if (hop == MAX_REDIRECTS) {
                    throw new IOException("重定向次数过多");
                }
                String location = resp.header("Location");
                if (location == null || location.isBlank()) {
                    throw new IOException("重定向缺少目标地址");
                }
                URI nextUri = currentUri.resolve(location.trim());
                currentUri = validatePublicHttpUrl(nextUri.toString());
                continue;
            }
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status);
            }
            break;
        }
        if (resp == null) {
            return "";
        }
        org.jsoup.nodes.Document doc = resp.parse();
        doc.select("script, style, noscript, header, footer, nav").remove();
        String text = doc.body() == null ? doc.text() : doc.body().text();
        return text.replaceAll("\\s{2,}", " ");
    }

    private String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }
}
