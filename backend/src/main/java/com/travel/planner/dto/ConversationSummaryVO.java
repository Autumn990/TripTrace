package com.travel.planner.dto;

import java.time.OffsetDateTime;

/** 会话列表摘要 VO（含标题、最新消息预览与消息条数）。 */
public record ConversationSummaryVO(
        String id,
        String title,
        String lastMessage,
        int messageCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    /** 兼容旧 5 参构造器（默认 messageCount = 0）。 */
    public ConversationSummaryVO(String id, String title, String lastMessage,
                                 OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        this(id, title, lastMessage, 0, createdAt, updatedAt);
    }
}
