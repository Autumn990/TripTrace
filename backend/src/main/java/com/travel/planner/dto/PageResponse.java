package com.travel.planner.dto;

import java.util.List;

/** 统一分页响应结构（面向前后端分离的标准列表契约）。 */
public record PageResponse<T>(
        List<T> items,
        int page,
        int size,
        long total,
        boolean hasMore
) {
    public static <T> PageResponse<T> of(List<T> items, int page, int size, long total) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, size);
        long offset = (long) (safePage - 1) * safeSize;
        boolean more = offset + items.size() < total;
        return new PageResponse<>(items, safePage, safeSize, total, more);
    }

    public static int normalizePage(Integer page) {
        return (page == null || page < 1) ? 1 : page;
    }

    public static int normalizeSize(Integer size, int defaultSize, int maxSize) {
        if (size == null || size < 1) {
            return defaultSize;
        }
        return Math.min(size, maxSize);
    }
}
