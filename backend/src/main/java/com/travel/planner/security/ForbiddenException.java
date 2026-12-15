package com.travel.planner.security;

/** 资源属主校验失败：登录用户访问他人资源。由全局异常处理转 403。 */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
