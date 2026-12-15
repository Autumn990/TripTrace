package com.travel.planner.dto;

import java.time.OffsetDateTime;
import java.util.List;

/** 收藏地点 VO（与仓储层隔离，含分类、个人推荐度、标签及开放时间/门票/坐标）。 */
public record FavoriteVO(
        String id,
        String name,
        String location,
        String dest,
        String note,
        String category,
        Double rating,
        List<String> tags,
        String openingHours,
        String ticketInfo,
        Double lng,
        Double lat,
        OffsetDateTime addedAt
) {
    public FavoriteVO(String id, String name, String location, String dest, String note, OffsetDateTime addedAt) {
        this(id, name, location, dest, note, "", null, List.of(), "", "", null, null, addedAt);
    }

    public FavoriteVO(String id, String name, String location, String dest, String note,
                      String category, Double rating, List<String> tags, OffsetDateTime addedAt) {
        this(id, name, location, dest, note, category, rating, tags, "", "", null, null, addedAt);
    }
}
