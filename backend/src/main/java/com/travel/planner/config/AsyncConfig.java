package com.travel.planner.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.concurrent.DelegatingSecurityContextExecutorService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 异步配置：使用 JDK21 虚拟线程承载 SSE 流式推送任务，避免占用容器工作线程。
 * 使用 DelegatingSecurityContextExecutorService 自动将登录态 SecurityContext 传播至后台线程。
 */
@Configuration
public class AsyncConfig {

    @Bean(name = "sseExecutor")
    public ExecutorService sseExecutor() {
        return new DelegatingSecurityContextExecutorService(Executors.newVirtualThreadPerTaskExecutor());
    }
}
