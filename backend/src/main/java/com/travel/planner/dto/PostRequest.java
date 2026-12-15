package com.travel.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 发布 / 编辑旅行帖子请求（可附带自己的旅行规划 ID）。 */
public record PostRequest(
        @NotBlank(message = "帖子标题不能为空")
        @Size(max = 160, message = "标题不能超过 160 个字符")
        String title,
        @Size(max = 128, message = "目的地名称过长")
        String destination,
        @NotBlank(message = "帖子正文不能为空")
        @Size(max = 5000, message = "正文内容不能超过 5000 个字符")
        String content,
        @Size(max = 32, message = "行程 ID 格式不正确")
        String tripId,
        String visibility,
        @Size(max = 9, message = "最多上传 9 张图片")
        List<String> images
) {
    public PostRequest(String title, String destination, String content, String tripId, String visibility) {
        this(title, destination, content, tripId, visibility, List.of());
    }
}
