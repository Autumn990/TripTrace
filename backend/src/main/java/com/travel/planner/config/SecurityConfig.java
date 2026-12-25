package com.travel.planner.config;

import com.travel.planner.security.JwtAuthFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * 安全配置：显式白名单公开接口 + 默认拒绝（anyRequest().authenticated()）。
 * <p>
 * 认证模型：无状态 JWT，由 JwtAuthFilter 解析并透传 role 权限；
 * 高危写/管理类接口（知识库上传删除、模型评测）限定 ADMIN 角色；
 * 资源属主校验在 Controller/Service 层按 owner_id 执行，越权返回 403。
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter) {
        this.jwtAuthFilter = jwtAuthFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(Customizer.withDefaults())
                // SSE 流式 POST 与前端分离部署均需关闭 CSRF；本应用无 Cookie 会话，CSRF 风险低
                .csrf(csrf -> csrf.disable())
                .headers(h -> h
                        .contentTypeOptions(Customizer.withDefaults())
                        .frameOptions(f -> f.deny())
                        .referrerPolicy(r -> r.policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // 静态资源与免登录只读分享页 / 只读分享 JSON / PWA 清单与 SW / 受控图片读取
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/favicon.ico", "/error",
                                "/manifest.webmanifest", "/sw.js",
                                "/css/**", "/js/**", "/img/**", "/share/*", "/api/share/*", "/api/media/*").permitAll()
                        // 认证公开端点：图形验证码 / 注册 / 登录 / 找回密码
                        .requestMatchers(HttpMethod.GET, "/api/auth/captcha", "/api/auth/security-question").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login", "/api/auth/reset-password").permitAll()
                        // 基础只读信息接口、热门目的地与公开主页/头像
                        .requestMatchers(HttpMethod.GET, "/api/status", "/api/weather", "/api/geo",
                                "/api/poi-image", "/api/info/poi-image", "/api/destinations/**", "/api/profile/user/*", "/api/profile/user/*/avatar").permitAll()
                        // 管理类高危接口：仅管理员可上传/删除知识库文档、运行与查看评测
                        .requestMatchers(HttpMethod.POST, "/api/knowledge/upload").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/knowledge/documents").hasRole("ADMIN")
                        .requestMatchers("/api/eval/**").hasRole("ADMIN")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        // 必须登录的个人资源（须放在通配规则之前）
                        .requestMatchers("/api/trip/mine/**", "/api/chat/mine", "/api/chat/conversations",
                                "/api/chat/conversations/**", "/api/favorites/**", "/api/favorites",
                                "/api/auth/me", "/api/profile/me", "/api/profile", "/api/profile/avatar",
                                "/api/posts/mine", "/api/posts/mine/**").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/trips").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/trips", "/api/trips/claim/*",
                                "/api/trips/join/*",
                                "/api/trips/*/items", "/api/trips/*/expenses",
                                "/api/trips/*/optimize-route", "/api/trips/*/checklist", "/api/trips/*/invite",
                                "/api/trips/*/revise", "/api/trips/*/revisions/**", "/api/trips/*/share",
                                "/api/media/upload",
                                "/api/auth/change-password", "/api/auth/delete-account",
                                "/api/workspace/draft/*/save", "/api/workspace/from-trip/*",
                                "/api/workspace/from-template/*", "/api/workspace/from-post/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/trips/*/expenses", "/api/trips/*/checklist",
                                "/api/trips/*/members", "/api/workspace/draft-by-conversation/*").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/trips/*", "/api/trips/*/expenses/*").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/trips/*", "/api/trips/*/checklist/*").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/trips/*", "/api/trips/*/share",
                                "/api/trips/*/expenses/*", "/api/trips/*/checklist/*", "/api/trips/*/members/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/trips/*/revisions").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/auth/security-question", "/api/posts", "/api/posts/**").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/posts/**").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/posts/**").authenticated()
                        // 社区公开帖子与评论只读浏览（私密帖由服务层做属主校验）
                        .requestMatchers(HttpMethod.GET, "/api/posts", "/api/posts/paged", "/api/posts/user/*", "/api/posts/*", "/api/posts/*/comments").permitAll()
                        // 默认拒绝：未显式声明白名单的所有写操作、AI 规划与个人/私有接口一律要求登录后访问（401）
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, resp, ex) -> {
                            resp.setStatus(401);
                            resp.setContentType("application/json;charset=UTF-8");
                            resp.getWriter().write("{\"error\":\"请先登录\"}");
                        })
                        .accessDeniedHandler((req, resp, ex) -> {
                            resp.setStatus(403);
                            resp.setContentType("application/json;charset=UTF-8");
                            resp.getWriter().write("{\"error\":\"无权访问该资源\"}");
                        }))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
