package com.travel.planner.dto;

import java.time.OffsetDateTime;

/** 社区帖子评论展示 VO。 */
public record PostCommentVO(
        String id,
        String postId,
        String authorUsername,
        String authorDisplayName,
        String authorAvatarUrl,
        String content,
        int likesCount,
        boolean likedByMe,
        boolean isMine,
        OffsetDateTime createdAt
) {
}
