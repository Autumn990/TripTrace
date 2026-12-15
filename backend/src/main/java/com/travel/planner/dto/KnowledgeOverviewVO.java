package com.travel.planner.dto;

import java.util.List;

/** 知识库文档概览 VO（合并文档清单与切片总数）。 */
public record KnowledgeOverviewVO(
        long totalChunks,
        List<DocumentSummary> documents
) {
    public record DocumentSummary(String source, long chunks) {
    }
}
