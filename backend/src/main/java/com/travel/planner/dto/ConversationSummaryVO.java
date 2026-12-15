package com.travel.planner.dto;

import java.time.OffsetDateTime;

/** 会话列表摘要 VO（替代仅返回纯 ID 列表）。 */
public record ConversationSummaryVO(
        String id,
        String title,
        String lastMessage,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
