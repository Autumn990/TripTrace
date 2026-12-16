package com.travel.planner.tools;

import com.travel.planner.service.AmapService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 天气查询工具（LLM Tool Calling）。
 * <p>
 * 为 Agent 提供目的地天气能力（实时实况 + 未来数日预报），支撑行程排期与活动建议。
 * 数据为高德开放平台 v3 天气接口的实时调用（经 AmapService），非模拟数据。
 * <p>
 * 本类实例由 ToolRegistry 收集为 ToolCallback，供 AgentService 的 ReAct 循环与 ChatService 对话链路使用。
 */
@Component
public class WeatherTools {

    // 高德 Web 服务封装；weatherInfo 内部先地理编码再查天气，一次调用实为两次高德请求
    private final AmapService amapService;

    public WeatherTools(AmapService amapService) {
        this.amapService = amapService;
    }

    /**
     * 城市天气查询：先地理编码拿到城市 adcode，再调高德 weatherInfo（extensions=all，含预报）。
     *
     * @param city 城市名，如「北京」
     * @return 多行文本：城市、实况（天气/温度/风向风力/湿度）、逐日预报各占若干行；
     *         接口缺字段时对应行自动跳过，失败时返回「天气查询失败: 原因」文本（不抛异常）
     */
    @Tool(name = "get_weather", description = "查询中国城市的实时天气与未来几天天气预报，用于行程规划前了解目的地天气。输入城市名，如：北京、杭州")
    public String getWeather(@ToolParam(description = "城市名称，如：北京") String city) {
        try {
            // 未配置 key 或城市名解析失败时抛异常，统一由 catch 转成提示文本
            Map<String, Object> info = amapService.weatherInfo(city);
            StringBuilder sb = new StringBuilder();
            sb.append("城市: ").append(info.get("city")).append("\n");
            Object current = info.get("current");
            // 高德对部分城市可能只给预报不给实况，用 instanceof 判空跳过，避免拼出 null
            if (current instanceof Map<?, ?> cur) {
                sb.append("当前天气: ").append(cur.get("condition"))
                        .append("，温度 ").append(cur.get("temperature")).append("℃")
                        .append("，").append(cur.get("windDirection")).append("风")
                        .append(cur.get("windPower")).append("级")
                        .append("，湿度 ").append(cur.get("humidity")).append("%\n");
            }
            // 预报逐日一行、字段顺序固定，方便模型按日期区间安排户外活动
            if (info.get("forecast") instanceof List<?> forecast && !forecast.isEmpty()) {
                sb.append("未来预报:\n");
                for (Object o : forecast) {
                    if (o instanceof Map<?, ?> day) {
                        sb.append("  ").append(day.get("date"))
                                .append(" 白天:").append(day.get("dayWeather"))
                                .append(" 夜间:").append(day.get("nightWeather"))
                                .append(" 气温:").append(day.get("nightTemp")).append("~")
                                .append(day.get("dayTemp")).append("℃\n");
                    }
                }
            }
            return sb.toString().trim();
        } catch (Exception e) {
            // 失败降级为文本观察：模型可改用城市别名重试，或跳过天气继续规划
            return "天气查询失败: " + e.getMessage();
        }
    }
}
