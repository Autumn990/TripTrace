package com.travel.planner.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 结构化行程模型（LLM JSON 输出与前端编辑态共用，字段宽松解析）。
 *
 * <p>保留原有全部字段与构造器兼容，同时补充：
 * - 行程原始约束（startDate / budgetLimit / budgetPerPerson / pace / interests），供后续修订校验与日历导出复用；
 * - 节点稳定标识与地理坐标（Item.id / lng / lat / durationMinutes），供前端手动编辑、节点 Diff 与地图联动。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TripPlan(
        String title,
        String destination,
        Integer days,
        String travelers,
        Double budgetEstimate,
        String summary,
        List<DayPlan> dayPlans,
        BudgetBreakdown budgetBreakdown,
        List<String> tips,
        /** 是否为降级行程（JSON 解析失败的文本兜底）。null 视作 false。 */
        Boolean degraded,
        /** 可行性校验风险提示（时段重叠/转场过久/超预算等）。 */
        List<String> warnings,
        /** 出发日期（yyyy-MM-dd，可选）。 */
        String startDate,
        /** 用户设定预算上限（可选，用于修订与手动编辑时持续校验是否超支）。 */
        Double budgetLimit,
        /** budgetLimit 是否按人均口径计（null 视作 true）。 */
        Boolean budgetPerPerson,
        /** 行程节奏偏好（休闲/适中/紧凑）。 */
        String pace,
        /** 用户兴趣标签列表。 */
        List<String> interests
) {

    /** 兼容 9 参旧构造器。 */
    public TripPlan(String title, String destination, Integer days, String travelers, Double budgetEstimate,
                    String summary, List<DayPlan> dayPlans, BudgetBreakdown budgetBreakdown, List<String> tips) {
        this(title, destination, days, travelers, budgetEstimate, summary, dayPlans, budgetBreakdown,
                tips, false, List.of(), null, null, null, null, null);
    }

    /** 兼容 11 参旧构造器（不含原始约束元数据）。 */
    public TripPlan(String title, String destination, Integer days, String travelers, Double budgetEstimate,
                    String summary, List<DayPlan> dayPlans, BudgetBreakdown budgetBreakdown, List<String> tips,
                    Boolean degraded, List<String> warnings) {
        this(title, destination, days, travelers, budgetEstimate, summary, dayPlans, budgetBreakdown,
                tips, degraded, warnings, null, null, null, null, null);
    }

    /** 基于现有行程更新告警/降级标记，保留全部约束与节点元数据。 */
    public TripPlan withWarnings(List<String> newWarnings) {
        return new TripPlan(title, destination, days, travelers, budgetEstimate, summary, dayPlans,
                budgetBreakdown, tips, Boolean.TRUE.equals(degraded), newWarnings,
                startDate, budgetLimit, budgetPerPerson, pace, interests);
    }

    /** 回填原始约束元数据（若新值为 null 则沿用旧值）。 */
    public TripPlan withConstraints(String newStartDate, Double newBudgetLimit, Boolean newBudgetPerPerson,
                                    String newPace, List<String> newInterests) {
        return new TripPlan(title, destination, days, travelers, budgetEstimate, summary, dayPlans,
                budgetBreakdown, tips, degraded, warnings,
                newStartDate != null && !newStartDate.isBlank() ? newStartDate.trim() : startDate,
                newBudgetLimit != null ? newBudgetLimit : budgetLimit,
                newBudgetPerPerson != null ? newBudgetPerPerson : budgetPerPerson,
                newPace != null && !newPace.isBlank() ? newPace.trim() : pace,
                newInterests != null && !newInterests.isEmpty() ? newInterests : interests);
    }

    /** 单日计划。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DayPlan(
            Integer dayIndex,
            String theme,
            List<Item> items
    ) {
    }

    /**
     * 单个行程条目 / 活动。
     * sourceType 取值 generated（模型生成）/ kb（知识库）/ web（联网检索）/ manual（用户手动编辑）。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(
            String time,
            String type,
            String title,
            String description,
            String location,
            Double cost,
            String tip,
            String sourceType,
            String sourceName,
            /** 节点稳定 ID（供前端编辑重排与精确 Diff）。 */
            String id,
            /** 经度（可选，由服务端地理编码自动回填或用户指定）。 */
            Double lng,
            /** 纬度（可选，由服务端地理编码自动回填或用户指定）。 */
            Double lat,
            /** 预计耗时（分钟，可选）。 */
            Integer durationMinutes
    ) {
        public Item(String time, String type, String title, String description,
                    String location, Double cost, String tip) {
            this(time, type, title, description, location, cost, tip, "generated", null, null, null, null, null);
        }

        public Item(String time, String type, String title, String description,
                    String location, Double cost, String tip, String sourceType, String sourceName) {
            this(time, type, title, description, location, cost, tip, sourceType, sourceName, null, null, null, null);
        }

        public Item withIdAndCoords(String newId, Double newLng, Double newLat, Integer newDuration) {
            return new Item(time, type, title, description, location, cost, tip, sourceType, sourceName,
                    newId != null ? newId : id,
                    newLng != null ? newLng : lng,
                    newLat != null ? newLat : lat,
                    newDuration != null ? newDuration : durationMinutes);
        }
    }

    /** 分项预算（单位：元）。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BudgetBreakdown(
            Double accommodation,
            Double food,
            Double transport,
            Double tickets,
            Double other
    ) {
    }
}
