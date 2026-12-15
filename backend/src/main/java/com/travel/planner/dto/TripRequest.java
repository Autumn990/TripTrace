package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 个性化行程生成请求。
 *
 * <p>前端发往 {@code POST /api/trips/generate} 或 {@code POST /api/trip/generate} 的请求体，经 {@code @Valid} 校验。
 */
public record TripRequest(
        /** 目的地（城市或区域），必填，长度不超过 128 字符。 */
        @NotBlank(message = "目的地不能为空")
        @Size(max = 128, message = "目的地长度不能超过 128 个字符")
        String destination,
        /** 出行天数；null 或小于 1 时兜底为 3，上限 15 天。 */
        Integer days,
        /** 出行人数说明，自由文本（如“2大人1小孩”）；null/空白兜底为“2人”。 */
        @Size(max = 64, message = "出行人数说明不能超过 64 个字符")
        String travelers,
        /** 人均预算（元），选填；若填写必须大于 0。 */
        @Positive(message = "预算必须大于 0")
        Double budget,
        /** 行程节奏偏好：休闲 | 适中 | 紧凑；null/空白兜底为“适中”。 */
        @Size(max = 32, message = "节奏偏好过长")
        String pace,
        /** 兴趣标签列表，null 或空列表表示未指定兴趣。 */
        List<String> interests,
        /** 出发日期（yyyy-MM-dd，可选）。 */
        @Pattern(regexp = "^(\\d{4}-\\d{2}-\\d{2})?$", message = "出发日期格式应为 yyyy-MM-dd")
        String startDate,
        /** 模型标识：auto | qwen | ollama。 */
        String model,
        /** 是否把攻略知识库（RAG）检索结果注入行程生成上下文。 */
        boolean useRag
) {
    public TripRequest {
        destination = destination == null ? null : destination.trim();
        days = (days == null || days < 1) ? 3 : Math.min(days, 15);
        travelers = (travelers == null || travelers.isBlank()) ? "2人" : travelers.trim();
        pace = (pace == null || pace.isBlank()) ? "适中" : pace.trim();
        model = (model == null || model.isBlank()) ? "auto" : model.trim().toLowerCase();
        if (budget != null && (Double.isNaN(budget) || Double.isInfinite(budget) || budget <= 0)) {
            throw new IllegalArgumentException("预算必须为大于 0 的有效数字");
        }
        if (startDate != null && !startDate.isBlank()) {
            String trimmed = startDate.trim();
            try {
                LocalDate.parse(trimmed);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("出发日期不合法，请使用有效的 yyyy-MM-dd 日期");
            }
            startDate = trimmed;
        } else {
            startDate = null;
        }
    }
}
