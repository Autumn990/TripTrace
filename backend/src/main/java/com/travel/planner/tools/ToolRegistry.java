package com.travel.planner.tools;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 工具注册器：合并本地 @Tool 方法与 MCP Client 暴露的工具（高德地图 MCP Server），
 * 统一注入 ChatClient / ReAct Agent。
 * <p>
 * 注册的本地工具共六个 @Tool 方法：get_weather、geocode、search_poi、
 * search_ticket_info、fetch_web_page、search_travel_guide，外加 MCP Client 自动装配的
 * 高德 MCP Server 工具（经 ObjectProvider 注入，MCP 未启用时集合为空）。
 * <p>
 * allTools() 的返回有两处消费：AgentService 放进 ToolCallingChatOptions（关闭框架内部工具执行、
 * 手动驱动循环），ChatService 经 ChatClient 的 spec.tools(...) 注入普通对话链路。
 */
@Component
public class ToolRegistry {

    private final WeatherTools weatherTools;
    private final GeoTools geoTools;
    private final TicketTools ticketTools;
    private final KnowledgeTools knowledgeTools;
    private final WebSearchTools webSearchTools;
    private final TripActionTools tripActionTools;
    private final ObjectProvider<ToolCallbackProvider> mcpToolProviders;
    // 工具集合启动后不再变化：缓存首次构建结果，volatile 保证多线程可见（allTools 用双检锁）
    private volatile ToolCallback[] cached;
    // MCP 工具数量同样缓存：状态轮询每次调 mcpToolCount 都触发 provider 扫描，没必要重复（B16）
    private volatile Integer cachedMcpCount;

    public ToolRegistry(WeatherTools weatherTools,
                        GeoTools geoTools,
                        TicketTools ticketTools,
                        KnowledgeTools knowledgeTools,
                        WebSearchTools webSearchTools,
                        TripActionTools tripActionTools,
                        ObjectProvider<ToolCallbackProvider> mcpToolProviders) {
        this.weatherTools = weatherTools;
        this.geoTools = geoTools;
        this.ticketTools = ticketTools;
        this.knowledgeTools = knowledgeTools;
        this.webSearchTools = webSearchTools;
        this.tripActionTools = tripActionTools;
        this.mcpToolProviders = mcpToolProviders;
    }

    /**
     * 本地工具 + MCP 工具（MCP 未启用时自动降级为仅本地工具）。
     * <p>
     * 首次调用构建后缓存，后续每轮对话直接读缓存：MethodToolCallbackProvider 每次构建
     * 都要反射扫描 @Tool 注解，这份开销不值得按轮重复支付。
     *
     * @return 本地 @Tool + MCP 的全量 ToolCallback 数组（消费方见类注释）
     */
    public ToolCallback[] allTools() {
        ToolCallback[] result = cached;
        if (result == null) {
            // 快路径未命中才加锁，锁内二次检查：并发首轮也只构建一次
            synchronized (this) {
                if (cached == null) {
                    // 1) 本地工具：反射扫描四个对象上的 @Tool/@ToolParam 生成工具定义与回调
                    List<ToolCallback> list = new ArrayList<>();
                    MethodToolCallbackProvider methodProvider = MethodToolCallbackProvider.builder()
                            .toolObjects(weatherTools, geoTools, ticketTools, knowledgeTools, webSearchTools, tripActionTools)
                            .build();
                    list.addAll(Arrays.asList(methodProvider.getToolCallbacks()));
                    // 2) MCP 工具：合并各 provider 暴露的回调；无 MCP 自动配置时 stream 为空，天然降级
                    mcpToolProviders.stream().forEach(p ->
                            list.addAll(Arrays.asList(p.getToolCallbacks())));
                    cached = list.toArray(new ToolCallback[0]);
                }
                result = cached;
            }
        }
        return result;
    }

    /**
     * MCP 侧工具数量（不含本地工具），供 InfoController 的状态接口判断 MCP 是否连通。
     *
     * @return MCP 工具总数，未启用 MCP 时为 0
     */
    public int mcpToolCount() {
        Integer hit = cachedMcpCount;
        if (hit != null) {
            return hit;
        }
        synchronized (this) {
            if (cachedMcpCount == null) {
                int[] count = {0};
                mcpToolProviders.stream().forEach(p -> count[0] += p.getToolCallbacks().length);
                cachedMcpCount = count[0];
            }
            return cachedMcpCount;
        }
    }
}
