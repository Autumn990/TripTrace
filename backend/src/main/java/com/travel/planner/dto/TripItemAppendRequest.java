package com.travel.planner.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 将地点/收藏快速追加到指定行程某一天的请求对象。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TripItemAppendRequest(
        @Min(value = 1, message = "日程天数从 1 开始")
        @Max(value = 15, message = "最多支持 15 天行程")
        Integer dayIndex,
        @Size(max = 32, message = "时段长度不能超过 32 个字符")
        String slot,
        @NotBlank(message = "地点名称不能为空")
        @Size(max = 160, message = "地点名称不能超过 160 个字符")
        String title,
        @Size(max = 32, message = "节点类型不能超过 32 个字符")
        String type,
        @Size(max = 255, message = "地址不能超过 255 个字符")
        String location,
        @Size(max = 500, message = "简介不能超过 500 个字符")
        String description,
        @DecimalMin(value = "0.0", message = "费用不能为负数")
        Double cost,
        @Size(max = 300, message = "贴士不能超过 300 个字符")
        String tip,
        Double lng,
        Double lat,
        Integer durationMinutes,
        Integer expectedVersion
) {
}
