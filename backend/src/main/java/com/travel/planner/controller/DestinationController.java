package com.travel.planner.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.planner.dto.DestinationDetailVO;
import com.travel.planner.dto.DestinationHotVO;
import com.travel.planner.service.DestinationService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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
                    "SELECT city_code, name, region, subtitle, cover_url, recommended_days, budget_per_person FROM destinations WHERE is_active = TRUE ORDER BY is_pinned DESC, heat_score DESC, name ASC",
                    (rs, i) -> new DestinationHotVO(
                            rs.getString("city_code"),
                            rs.getString("name"),
                            rs.getString("subtitle"),
                            "热门城市",
                            rs.getString("region"),
                            rs.getString("cover_url"),
                            rs.getString("recommended_days"),
                            3,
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
        try {
            return destinationService.getCityDetail(cityCode);
        } catch (IllegalArgumentException notPreset) {
            List<String> rows = jdbc.query(
                    "SELECT detail_json FROM destinations WHERE city_code = ?",
                    (rs, i) -> rs.getString("detail_json"),
                    cityCode
            );
            if (!rows.isEmpty() && rows.get(0) != null) {
                try {
                    return objectMapper.readValue(rows.get(0), DestinationDetailVO.class);
                } catch (Exception ignored) {
                }
            }
            throw notPreset;
        }
    }
}
