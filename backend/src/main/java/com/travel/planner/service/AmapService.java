package com.travel.planner.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 高德开放平台 Web 服务封装：地理编码 / 天气 / POI 搜索。
 * <p>
 * 已配置显式连接/读取超时（3s/5s）与有界 LRU 地理编码缓存（上限 500 条），
 * 避免弱网拖垮行程生成与重复地理编码开销。
 */
@Service
public class AmapService {

    private static final int GEOCODE_CACHE_MAX = 500;

    private final String key;
    private final RestClient client;
    private final Map<String, Map<String, Object>> geocodeCache = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Map<String, Object>> eldest) {
                    return size() > GEOCODE_CACHE_MAX;
                }
            });

    public AmapService(@Value("${travel.amap.key:}") String key,
                       @Value("${travel.amap.base-url:https://restapi.amap.com}") String baseUrl) {
        this.key = key;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public boolean isConfigured() {
        return key != null && !key.isBlank();
    }

    private void requireKey() {
        if (!isConfigured()) {
            throw new IllegalStateException("未配置高德 API Key（AMAP_API_KEY），无法调用地理服务");
        }
    }

    /** 地理编码：地址 -> {adcode, formatted, lng, lat}（带 LRU 缓存）。 */
    public Map<String, Object> geocode(String address) {
        requireKey();
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("地址不能为空");
        }
        String cacheKey = address.trim();
        Map<String, Object> cached = geocodeCache.get(cacheKey);
        if (cached != null) {
            return new LinkedHashMap<>(cached);
        }

        JsonNode resp = client.get()
                .uri(uri -> uri.path("/v3/geocode/geo")
                        .queryParam("address", cacheKey)
                        .queryParam("key", key)
                        .build())
                .retrieve()
                .body(JsonNode.class);
        if (resp == null || !"1".equals(resp.path("status").asText())
                || resp.path("geocodes").isEmpty()) {
            throw new IllegalArgumentException("地理编码失败：未找到地址「" + cacheKey + "」");
        }
        JsonNode geo = resp.path("geocodes").get(0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("adcode", geo.path("adcode").asText());
        result.put("formatted", geo.path("formatted_address").asText());
        String[] lngLat = geo.path("location").asText().split(",");
        if (lngLat.length == 2) {
            try {
                result.put("lng", Double.parseDouble(lngLat[0].trim()));
                result.put("lat", Double.parseDouble(lngLat[1].trim()));
            } catch (NumberFormatException ignored) {
                // 个别异常格式坐标跳过，避免向前端暴露 NumberFormatException
            }
        }
        geocodeCache.put(cacheKey, Collections.unmodifiableMap(new LinkedHashMap<>(result)));
        return result;
    }

    /**
     * 天气查询：城市名 -> 实况 + 预报。
     *
     * <p>先地理编码取 adcode——高德天气接口的 city 参数实际要求行政区划代码而非城市名；
     * Key 校验复用 geocode 内部的 requireKey()。
     *
     * @param city 城市或景区名称，作为地理编码的地址文本
     * @return 含 city / adcode / lng / lat / forecast（逐日预报列表）以及 current（实况，见方法内说明）的 Map
     * @throws IllegalArgumentException 地理编码失败（地址无法解析）
     * @throws IllegalStateException    API Key 未配置，或天气接口 status 非 "1"
     */
    public Map<String, Object> weatherInfo(String city) {
        // 高德天气接口只认 adcode，先借地理编码把城市名换成行政区划代码。
        Map<String, Object> geo = geocode(city);
        String adcode = String.valueOf(geo.get("adcode"));
        // 高德 v3 天气接口的约定：extensions=all 只返回 forecasts（预报），
        // extensions=base 才返回 lives（实况），两种数据无法一次取回，因此分两次请求合并。
        JsonNode resp = requestWeather(adcode, "all");

        Map<String, Object> result = new LinkedHashMap<>();
        // 城市名优先取高德预报里的规范名称；forecasts 数组缺失时 asText(默认值) 回退到地理编码的标准化地址。
        result.put("city", resp.path("forecasts").path(0).path("city").asText(
                String.valueOf(geo.getOrDefault("formatted", city))));
        result.put("adcode", adcode);
        result.put("lng", geo.get("lng"));
        result.put("lat", geo.get("lat"));

        // 实况来自单独的 base 请求；失败或无数据时 current 缺省，不影响预报主链路（前端只展示预报）。
        try {
            JsonNode live = requestWeather(adcode, "base").path("lives").path(0);
            if (!live.isMissingNode()) {
                Map<String, Object> current = new LinkedHashMap<>();
                current.put("condition", live.path("weather").asText());
                current.put("temperature", live.path("temperature").asText());
                current.put("windDirection", live.path("winddirection").asText());
                current.put("windPower", live.path("windpower").asText());
                current.put("humidity", live.path("humidity").asText());
                current.put("reportTime", live.path("reporttime").asText());
                result.put("current", current);
            }
        } catch (Exception ignored) {
        }

        List<Map<String, Object>> forecast = new ArrayList<>();
        JsonNode casts = resp.path("forecasts").path(0).path("casts");
        if (casts.isArray()) {
            for (JsonNode cast : casts) {
                Map<String, Object> day = new LinkedHashMap<>();
                day.put("date", cast.path("date").asText());
                day.put("dayWeather", cast.path("dayweather").asText());
                day.put("nightWeather", cast.path("nightweather").asText());
                day.put("dayTemp", cast.path("daytemp").asText());
                day.put("nightTemp", cast.path("nighttemp").asText());
                forecast.add(day);
            }
        }
        result.put("forecast", forecast);
        return result;
    }

    /**
     * 调高德天气接口并校验业务状态码。
     *
     * @param adcode     行政区划代码
     * @param extensions base=实况（lives）/ all=预报（forecasts）
     * @return 已确认 status=="1" 的接口响应
     * @throws IllegalStateException 响应为空或业务状态码非成功
     */
    private JsonNode requestWeather(String adcode, String extensions) {
        JsonNode resp = client.get()
                .uri(uri -> uri.path("/v3/weather/weatherInfo")
                        .queryParam("city", adcode)
                        .queryParam("extensions", extensions)
                        .queryParam("key", key)
                        .build())
                .retrieve()
                .body(JsonNode.class);
        if (resp == null || !"1".equals(resp.path("status").asText())) {
            throw new IllegalStateException("天气查询失败：高德接口返回异常");
        }
        return resp;
    }

    /**
     * POI 关键词搜索。
     *
     * @param keywords 搜索关键词（如"西湖 停车场"）
     * @param city     城市名或 adcode；citylimit=true 时结果限定在该城市内，null 按空串处理
     * @param limit    期望返回条数，作为 offset（每页条数）传给高德，v3 接口单页上限 25 条
     * @return POI 列表（name / address / type / location）；接口失败或无结果时返回空列表，不抛异常
     */
    public List<Map<String, Object>> poiSearch(String keywords, String city, int limit) {
        requireKey();
        JsonNode resp = client.get()
                .uri(uri -> uri.path("/v3/place/text")
                        .queryParam("keywords", keywords)
                        .queryParam("city", city == null ? "" : city)
                        .queryParam("citylimit", "true")
                        .queryParam("offset", Math.min(limit, 25))
                        .queryParam("page", 1)
                        .queryParam("key", key)
                        .build())
                .retrieve()
                .body(JsonNode.class);
        List<Map<String, Object>> list = new ArrayList<>();
        // 与 geocode/weatherInfo 不同：POI 属于锦上添花的检索，status 非 "1" 时静默降级为空列表，不阻断调用方主流程。
        if (resp == null || !"1".equals(resp.path("status").asText())) {
            return list;
        }
        JsonNode pois = resp.path("pois");
        if (pois.isArray()) {
            for (JsonNode poi : pois) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", poi.path("name").asText());
                item.put("address", poi.path("address").asText());
                item.put("type", poi.path("type").asText());
                item.put("location", poi.path("location").asText());
                list.add(item);
            }
        }
        return list;
    }
}
