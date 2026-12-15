package com.travel.planner.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 新增收藏地点请求（支持地点分类、个人评分与多选标签）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FavoriteCreateRequest(
        @NotBlank(message = "地点名称不能为空")
        @Size(max = 200, message = "地点名称不能超过 200 个字符")
        String name,
        @Size(max = 255, message = "地址不能超过 255 个字符")
        String location,
        @Size(max = 128, message = "目的地不能超过 128 个字符")
        String dest,
        @Size(max = 1000, message = "备注不能超过 1000 个字符")
        String note,
        @Size(max = 32, message = "地点分类不能超过 32 个字符")
        String category,
        @DecimalMin(value = "0.0", message = "评分不能低于 0")
        @DecimalMax(value = "5.0", message = "评分不能超过 5")
        Double rating,
        List<String> tags,
        @Size(max = 128, message = "开放时间不能超过 128 个字符")
        String openingHours,
        @Size(max = 200, message = "门票信息不能超过 200 个字符")
        String ticketInfo,
        Double lng,
        Double lat
) {
    public FavoriteCreateRequest(String name, String location, String dest, String note) {
        this(name, location, dest, note, null, null, null, null, null, null, null);
    }

    public FavoriteCreateRequest(String name, String location, String dest, String note,
                                 String category, Double rating, List<String> tags) {
        this(name, location, dest, note, category, rating, tags, null, null, null, null);
    }
}
