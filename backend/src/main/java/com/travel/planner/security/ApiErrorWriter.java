package com.travel.planner.security;

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.time.Instant;

/** 统一过滤器和拦截器错误 JSON 响应写入器，字段结构对齐 GlobalExceptionHandler。 */
public final class ApiErrorWriter {

    private ApiErrorWriter() {
    }

    public static void write(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        String safeCode = escapeJson(code == null ? "ERROR" : code);
        String safeMsg = escapeJson(message == null ? "请求失败" : message);
        String ts = Instant.now().toString();
        response.getWriter().write(
                "{\"code\":\"" + safeCode + "\",\"message\":\"" + safeMsg
                        + "\",\"error\":\"" + safeMsg + "\",\"timestamp\":\"" + ts + "\"}"
        );
    }

    private static String escapeJson(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
