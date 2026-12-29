package com.travel.planner.controller;

import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全局异常处理：统一 JSON 错误响应。
 * <p>
 * 响应体同时包含标准字段 code + message，并保留 error 字段以向后兼容现有前端调用。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Map<String, Object>> unauthorized(UnauthorizedException e) {
        String msg = safeMessage(e.getMessage(), "请先登录");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(errorBody("UNAUTHORIZED", msg, null));
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    public ResponseEntity<Map<String, Object>> duplicateKey(org.springframework.dao.DuplicateKeyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(errorBody("CONFLICT", "资源已存在，请勿重复提交", null));
    }

    @ExceptionHandler(com.travel.planner.exception.ConcurrentTripUpdateException.class)
    public ResponseEntity<Map<String, Object>> concurrentTripUpdate(
            com.travel.planner.exception.ConcurrentTripUpdateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(errorBody("CONCURRENT_UPDATE", e.getMessage(), null));
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, Object>> notFound(ResourceNotFoundException e) {
        String msg = safeMessage(e.getMessage(), "目标资源不存在");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody("NOT_FOUND", msg, null));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> noResource(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody("NOT_FOUND", "接口路径不存在", null));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> methodNotAllowed(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(errorBody("METHOD_NOT_ALLOWED", "不支持的请求方式", null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        String msg = safeMessage(e.getMessage(), "请求参数不合法");
        return ResponseEntity.badRequest().body(errorBody("BAD_REQUEST", msg, null));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> illegalState(IllegalStateException e) {
        log.error("服务状态异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(errorBody("INTERNAL_ERROR", "服务状态异常，请稍后重试", null));
    }

    /** 资源属主校验失败或权限不足：403，固定文案不泄露资源是否存在。 */
    @ExceptionHandler({
            com.travel.planner.security.ForbiddenException.class,
            AccessDeniedException.class
    })
    public ResponseEntity<Map<String, Object>> forbidden(Exception e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(errorBody("FORBIDDEN", "无权访问该资源", null));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> invalidArguments(MethodArgumentNotValidException e) {
        List<Map<String, Object>> details = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.<String, Object>of(
                        "field", fe.getField(),
                        "message", fe.getDefaultMessage() == null ? "参数不合法" : fe.getDefaultMessage()))
                .toList();
        return ResponseEntity.badRequest().body(errorBody("VALIDATION_ERROR", "请求参数校验失败", details));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> unreadableBody(HttpMessageNotReadableException e) {
        Throwable root = e.getMostSpecificCause();
        if (root instanceof IllegalArgumentException iae && iae.getMessage() != null && !iae.getMessage().isBlank()) {
            return ResponseEntity.badRequest().body(errorBody("BAD_REQUEST", iae.getMessage(), null));
        }
        return ResponseEntity.badRequest().body(errorBody("INVALID_BODY", "请求体缺失或格式不正确", null));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> maxUploadSize(MaxUploadSizeExceededException e) {
        return ResponseEntity.badRequest().body(errorBody("FILE_TOO_LARGE", "上传文件体积超出限制", null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> serverError(Exception e) {
        log.error("接口异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(errorBody("INTERNAL_ERROR", "服务暂时不可用，请稍后重试", null));
    }

    private static String safeMessage(String raw, String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw;
    }

    private static Map<String, Object> errorBody(String code, String message, Object details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        body.put("error", message);
        if (details != null) {
            body.put("details", details);
        }
        return body;
    }
}
