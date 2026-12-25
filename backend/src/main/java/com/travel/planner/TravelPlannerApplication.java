package com.travel.planner;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 应用启动入口：引导 Spring Boot 容器、启动内嵌 Tomcat，是整个请求链路的起点。
 * 负责装配 config 包下的配置类（AiConfig 的模型 / 记忆 Bean、AsyncConfig 的 sseExecutor 线程池、
 * WebConfig 的 CORS 规则），并扫描注册 com.travel.planner 下所有 @RestController / @Service 等组件；
 * 同时托管 src/main/resources/static 下的前端页面，浏览器经 controller 的 SSE 接口获取流式结果。
 */
@SpringBootApplication
@EnableScheduling
public class TravelPlannerApplication {

    /**
     * JVM 主方法：创建 Spring 应用上下文后，由内嵌 Tomcat 持续接管请求分发，此方法随应用运行而阻塞。
     *
     * @param args 命令行启动参数（如 --spring.profiles.active=prod），原样透传给 SpringApplication
     */
    public static void main(String[] args) {
        SpringApplication.run(TravelPlannerApplication.class, args);
    }
}
