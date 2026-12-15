package com.travel.planner.dto;

import java.util.List;

/**
 * 城市目的地详情页完整数据模型。
 */
public record DestinationDetailVO(
        String cityCode,
        String name,
        String headline,
        String subtitle,
        String tag,
        String coverUrl,
        String bestSeason,
        String recommendedDays,
        Integer budgetPerPerson,
        List<LandmarkVO> landmarks,
        List<RouteTemplateSummaryVO> routes
) {

    /** 必去经典地标卡片（含当前登录用户的实时收藏状态）。 */
    public record LandmarkVO(
            String id,
            String name,
            String location,
            String imageUrl,
            Double rating,
            String visitedCountText,
            String summary,
            List<String> tags,
            String category,
            Double lng,
            Double lat,
            boolean favorited,
            String favoriteId
    ) {
    }

    /** 精选参考路线卡片摘要。 */
    public record RouteTemplateSummaryVO(
            String templateId,
            String title,
            String highlightTag,
            String highlightTone,
            List<DaySummaryVO> daysSummary,
            Integer days,
            String daysLabel,
            String audienceNote,
            Integer budgetPerPerson,
            String pace
    ) {
    }

    /** 参考路线单日要点摘要。 */
    public record DaySummaryVO(
            Integer dayIndex,
            String dayLabel,
            String routeText
    ) {
    }
}
