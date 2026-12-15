package com.travel.planner.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 更新收藏地点备注与详情请求。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FavoriteUpdateRequest(
        @Size(max = 1000, message = "备注不能超过 1000 个字符")
        String note,
        @Size(max = 128, message = "开放时间不能超过 128 个字符")
        String openingHours,
        @Size(max = 200, message = "门票信息不能超过 200 个字符")
        String ticketInfo,
        @Size(max = 32, message = "分类不能超过 32 个字符")
        String category,
        @DecimalMin(value = "0.0", message = "评分不能低于 0")
        @DecimalMax(value = "5.0", message = "评分不能超过 5")
        Double rating,
        List<String> tags,
        Double lng,
        Double lat
) {
}
