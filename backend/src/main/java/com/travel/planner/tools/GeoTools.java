package com.travel.planner.tools;

import com.travel.planner.service.AmapService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 地理位置工具：地理编码 + POI 搜索（LLM Tool Calling）。
 * <p>
 * 为 ReAct Agent 提供两项位置能力：geocode 把自然语言地址解析为经纬度坐标与行政区划码，
 * search_poi 在指定城市内检索景点/餐厅/酒店等兴趣点。数据均为高德开放平台 v3 Web API
 * 的实时调用（见 AmapService），未配置 travel.amap.key 时底层直接抛异常。
 * <p>
 * 异常与空结果都在方法内转成中文提示文本返回——失败也是一种可回填给模型的 observation，
 * 让 Agent 换关键词重试或降级回答，而不是中断整个规划循环。
 * 本类实例由 ToolRegistry 收集为 ToolCallback，供 AgentService 的 ReAct 循环与 ChatService 对话链路使用。
 */
@Component
public class GeoTools {

    // 高德 Web 服务封装：所有外呼前先校验 API Key，未配置时抛异常
    private final AmapService amapService;

    public GeoTools(AmapService amapService) {
        this.amapService = amapService;
    }

    /**
     * 地址地理编码：真调高德 v3 geocode 接口，成功时取第一条 geocode 结果。
     *
     * @param address 地址或地点描述，如「杭州西湖」
     * @return 单行摘要「地址 | 坐标 | 行政区划码」；失败时返回「地理编码失败: 原因」文本而非抛异常
     */
    @Tool(name = "geocode", description = "将地址转换为经纬度坐标与行政区划编码，用于确定景点/城市位置。输入地址描述，如：杭州西湖")
    public String geocode(@ToolParam(description = "地址描述") String address) {
        try {
            // 地址查不到或接口异常时 AmapService 抛异常，统一由下方 catch 转成提示文本
            Map<String, Object> geo = amapService.geocode(address);
            // 单行竖线分隔：压缩 observation 的 token 占用，坐标/行政区划码可被后续工具直接引用；
            // 经纬度用 getOrDefault 兜底 "?"（高德对极少数地址不返回坐标）
            return "地址: " + geo.get("formatted")
                    + " | 坐标: " + geo.getOrDefault("lng", "?") + "," + geo.getOrDefault("lat", "?")
                    + " | 行政区划码: " + geo.get("adcode");
        } catch (Exception e) {
            // 错误以文本形式返回：模型可据此改写地址描述重试
            return "地理编码失败: " + e.getMessage();
        }
    }

    /**
     * 城市内 POI 搜索：真调高德 v3 place/text 接口，接口侧固定 citylimit=true，结果限定在该城市。
     *
     * @param keywords 关键词，如「景点」「博物馆」
     * @param city     城市名，如「杭州」
     * @return 行式列表：首行为结果总数，随后每行一个 POI「名称 | 地址 | 类型 | 坐标」；
     *         空结果或失败时返回带下一步建议的提示文本
     */
    @Tool(name = "search_poi", description = "搜索指定城市内的兴趣点（景点/餐厅/酒店等），返回名称、地址与类型。如搜索'杭州 景点'")
    public String searchPoi(@ToolParam(description = "关键词，如：景点/餐厅/酒店/博物馆") String keywords,
                            @ToolParam(description = "城市名，如：杭州") String city) {
        try {
            // 固定取 8 条（AmapService 内部还会与上限 25 取小）：控制回填给模型的观察文本长度
            List<Map<String, Object>> pois = amapService.poiSearch(keywords, city, 8);
            // 空结果不当作故障：提示语直接建议换关键词/城市，引导模型发起下一轮调用
            if (pois.isEmpty()) {
                return "未搜索到相关 POI（可尝试更换关键词或城市名）";
            }
            // 逐行输出、字段顺序固定：LLM 对行式列表抽取最稳，坐标列可直接传给后续工具
            StringBuilder sb = new StringBuilder("共找到 ").append(pois.size()).append(" 个结果:\n");
            for (Map<String, Object> poi : pois) {
                sb.append("- ").append(poi.get("name"))
                        .append(" | 地址: ").append(poi.get("address"))
                        .append(" | 类型: ").append(poi.get("type"))
                        .append(" | 坐标: ").append(poi.get("location")).append("\n");
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "POI 搜索失败: " + e.getMessage();
        }
    }
}
