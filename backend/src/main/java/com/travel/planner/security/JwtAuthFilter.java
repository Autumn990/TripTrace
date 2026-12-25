package com.travel.planner.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * JWT 过滤器：从 Authorization: Bearer &lt;token&gt; 解析用户并设置 SecurityContext。
 * 无效 token 不直接拒绝（由下游端点决定是否要求认证），保证游客公开接口仍可用。
 */
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtUtil jwt;
    private final AuthService authService;

    public JwtAuthFilter(JwtUtil jwt, @org.springframework.context.annotation.Lazy AuthService authService) {
        this.jwt = jwt;
        this.authService = authService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ") && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                String token = header.substring(7).trim();
                JwtUtil.JwtPrincipal principal = jwt.parse(token);
                boolean sessionOk = authService == null
                        || (authService.isSessionActive(principal.username(), token)
                        && authService.isTokenVersionValid(principal.username(), principal.tokenVersion()));
                if (sessionOk) {
                    String effectiveRole = authService == null
                            ? principal.role()
                            : authService.resolveEffectiveRole(principal.username(), principal.role());
                    if (effectiveRole == null) {
                        chain.doFilter(request, response);
                        return;
                    }
                    String method = request.getMethod();
                    String uri = request.getRequestURI();
                    boolean isWriteMethod = !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method) && !"OPTIONS".equalsIgnoreCase(method);
                    if (isWriteMethod && uri != null && !uri.startsWith("/api/auth/") && authService != null && authService.isUserBanned(principal.username())) {
                        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        response.setContentType("application/json;charset=UTF-8");
                        response.getWriter().write("{\"error\":\"您的账号已被封禁，当前仅支持只读查看\"}");
                        return;
                    }
                    var auth = new UsernamePasswordAuthenticationToken(principal.username(), null,
                            List.of(new SimpleGrantedAuthority("ROLE_" + effectiveRole)));
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            } catch (Exception ignored) {
                // 无效/过期 token：不设置认证，交由端点按"未登录"处理
            }
        }
        chain.doFilter(request, response);
    }
}
