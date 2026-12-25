package com.travel.planner.config;

import com.travel.planner.security.SecurityQuestionInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;
import java.util.List;

/**
 * Web 配置：CORS 来源由配置项控制，并挂载已登录未设密保门禁拦截器。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${travel.cors.allowed-origins:*}")
    String allowedOrigins;

    private final SecurityQuestionInterceptor securityQuestionInterceptor;
    private final com.travel.planner.security.AiRateLimitInterceptor aiRateLimitInterceptor;

    public WebConfig(SecurityQuestionInterceptor securityQuestionInterceptor,
                     com.travel.planner.security.AiRateLimitInterceptor aiRateLimitInterceptor) {
        this.securityQuestionInterceptor = securityQuestionInterceptor;
        this.aiRateLimitInterceptor = aiRateLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(aiRateLimitInterceptor)
                .addPathPatterns("/api/workspace/plan/stream", "/api/chat/**", "/api/agent/**",
                        "/api/trips/generate", "/api/trip/generate",
                        "/api/trips/*/revise", "/api/trip/mine/*/revise",
                        "/api/eval/run", "/api/media/upload",
                        "/api/poi-image", "/api/info/poi-image");
        registry.addInterceptor(securityQuestionInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/**", "/api/status", "/api/poi-image", "/api/info/poi-image", "/api/media/*");
    }

    /**
     * 注册跨域映射：按配置决定是否放开来源。
     *
     * @param registry Spring MVC 的 CORS 注册表，addMapping 的路径模式决定规则生效的接口范围
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // 仅覆盖 /api/** 前缀，管理端点与静态资源不在放行范围内
        var registration = registry.addMapping("/api/**")
                // OPTIONS 是浏览器预检请求，必须显式放行；PATCH 用于行程重命名
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                // 放行请求头；跨域带自定义头（如 Authorization）时需要
                .allowedHeaders("*")
                // 预检结果缓存 3600 秒，降低流式对话场景的预检往返开销
                .maxAge(3600);

        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (origins.contains("*")) {
            // 开发模式：回显任意 Origin。用 allowedOriginPatterns 而非 allowedOrigins("*")，
            // 后者在 allowCredentials 开启时会被容器拒绝
            registration.allowedOriginPatterns("*");
        } else {
            // 部署模式：仅列出的具体来源可通过预检（B10 验收点）
            registration.allowedOrigins(origins.toArray(String[]::new));
        }
    }
}
