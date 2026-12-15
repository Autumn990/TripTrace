package com.travel.planner.exception;

/** 未认证或登录失效（映射为 HTTP 401）。 */
public class UnauthorizedException extends RuntimeException {
    public UnauthorizedException(String message) {
        super(message);
    }
}
