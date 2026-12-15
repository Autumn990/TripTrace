package com.travel.planner.dto;

import jakarta.validation.constraints.Size;

/** 用户个人资料更新请求（头像、昵称、个人签名、个人简介）。 */
public record ProfileUpdateRequest(
        @Size(max = 64, message = "昵称不能超过 64 个字符")
        String nickname,
        @Size(max = 400000, message = "头像数据过大，请换用更小的图片")
        String avatarUrl,
        @Size(max = 160, message = "个人签名不能超过 160 个字符")
        String signature,
        @Size(max = 1000, message = "个人简介不能超过 1000 个字符")
        String bio
) {
}
