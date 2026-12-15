package com.travel.planner.dto;

/**
 * 首页「热门推荐」城市卡片返回对象。
 */
public record DestinationHotVO(
        String cityCode,
        String name,
        String subtitle,
        String tag,
        String region,
        String coverUrl,
        String recommendedDays,
        Integer days,
        Integer budgetPerPerson
) {
}
