package com.travel.planner.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.DestinationDetailVO;
import com.travel.planner.dto.DestinationHotVO;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.service.DestinationService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 热门城市目的地与精选参考路线接口（公开只读；登录态下自动附带地标收藏状态）。
 */
@RestController
@RequestMapping("/api/destinations")
public class DestinationController {

    private final DestinationService destinationService;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public DestinationController(DestinationService destinationService, JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.destinationService = destinationService;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/hot")
    public List<DestinationHotVO> listHot() {
        try {
            List<DestinationHotVO> rows = jdbc.query(
                    "SELECT city_code, name, region, COALESCE(NULLIF(tag, ''), '热门城市') AS tag, COALESCE(card_days, 3) AS card_days, subtitle, cover_url, recommended_days, budget_per_person FROM destinations WHERE is_active = TRUE ORDER BY is_pinned DESC, heat_score DESC, name ASC",
                    (rs, i) -> new DestinationHotVO(
                            rs.getString("city_code"),
                            rs.getString("name"),
                            rs.getString("subtitle"),
                            rs.getString("tag"),
                            rs.getString("region"),
                            rs.getString("cover_url"),
                            rs.getString("recommended_days"),
                            rs.getInt("card_days"),
                            rs.getInt("budget_per_person")
                    )
            );
            if (!rows.isEmpty()) return rows;
        } catch (Exception ignored) {
        }
        return destinationService.listHotDestinations();
    }

    @GetMapping("/{cityCode}")
    public DestinationDetailVO detail(@PathVariable String cityCode) {
        Map<String, Object> dbRow = null;
        try {
            List<Map<String, Object>> found = jdbc.queryForList(
                    "SELECT subtitle, COALESCE(NULLIF(tag, ''), '') AS tag, cover_url, budget_per_person, detail_json, is_active FROM destinations WHERE city_code = ?",
                    cityCode
            );
            if (!found.isEmpty()) {
                dbRow = found.get(0);
                if (Boolean.FALSE.equals(dbRow.get("is_active"))) {
                    throw new ResourceNotFoundException("该目的地暂未上架");
                }
            }
        } catch (ResourceNotFoundException e) {
            throw e;
        } catch (Exception ignored) {
        }

        try {
            DestinationDetailVO preset = destinationService.getCityDetail(cityCode);
            if (dbRow != null) {
                String dbSub = dbRow.get("subtitle") == null ? null : String.valueOf(dbRow.get("subtitle")).trim();
                String dbTag = dbRow.get("tag") == null ? null : String.valueOf(dbRow.get("tag")).trim();
                String dbCover = dbRow.get("cover_url") == null ? null : String.valueOf(dbRow.get("cover_url")).trim();
                Integer dbBudget = dbRow.get("budget_per_person") instanceof Number n ? n.intValue() : null;
                return new DestinationDetailVO(
                        preset.cityCode(),
                        preset.name(),
                        preset.headline(),
                        (dbSub != null && !dbSub.isEmpty()) ? dbSub : preset.subtitle(),
                        (dbTag != null && !dbTag.isEmpty()) ? dbTag : preset.tag(),
                        (dbCover != null && !dbCover.isEmpty()) ? dbCover : preset.coverUrl(),
                        preset.bestSeason(),
                        preset.recommendedDays(),
                        dbBudget != null ? dbBudget : preset.budgetPerPerson(),
                        preset.landmarks(),
                        preset.routes()
                );
            }
            return preset;
        } catch (ResourceNotFoundException | IllegalArgumentException notPreset) {
            if (dbRow != null && dbRow.get("detail_json") != null) {
                try {
                    return objectMapper.readValue(String.valueOf(dbRow.get("detail_json")), DestinationDetailVO.class);
                } catch (Exception ignored) {
                }
            }
            throw notPreset;
        }
    }
}
