package com.travel.planner.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 异步配置：使用 JDK21 虚拟线程承载 SSE 流式推送任务，避免占用容器工作线程。
 */
@Configuration
public class AsyncConfig {

    /**
     * 产出名为 "sseExecutor" 的 ExecutorService（每个任务一条 JDK21 虚拟线程）。
     * 被 ChatController 与 AgentController 通过 @Qualifier("sseExecutor") 注入，
     * 用于 CompletableFuture.runAsync 承载整条流式回调链：模型 token 推送、ReAct 多轮推理、
     * 高德 / 知识库工具调用，均在控制器返回 SseEmitter 之后于该线程池上异步执行。
     * <p>
     * 选虚拟线程而非固定大小平台线程池的原因：每个 SSE 连接对应一条存活数分钟、
     * 绝大部分时间阻塞在等待模型吐字（IO）上的任务；平台线程方案下并发用户数会直接
     * 受池大小限制，虚拟线程的挂起不占用载体线程，可按连接数自由扩展。
     * 不设池上限是有意为之，连接压力由控制器侧 SseEmitter 的超时（5/10 分钟）兜底回收。
     *
     * @return 每任务一虚拟线程的执行器，应用关闭时由 Spring 销毁
     */
    @Bean(name = "sseExecutor")
    public ExecutorService sseExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
