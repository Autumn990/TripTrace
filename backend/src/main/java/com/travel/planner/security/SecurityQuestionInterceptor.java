package com.travel.planner.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 密保强制门禁拦截器：已登录但尚未设置密保问题的用户，在完成密保设置前不允许访问业务接口。
 */
@Component
public class SecurityQuestionInterceptor implements HandlerInterceptor {

    private final AuthService authService;

    public SecurityQuestionInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            if (!authService.isSecurityConfigured(auth.getName())) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"error\":\"请先设置密保问题后再使用系统\",\"code\":\"SECURITY_QUESTION_REQUIRED\"}");
                return false;
            }
        }
        return true;
    }
}
