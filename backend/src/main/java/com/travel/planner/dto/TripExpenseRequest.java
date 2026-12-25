package com.travel.planner.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** 行程每日消费记账请求对象（新增 / 编辑共用，支持 AA 付款人与分摊人）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TripExpenseRequest(
        @Min(value = 1, message = "日程天数从 1 开始")
        @Max(value = 15, message = "最多支持 15 天行程")
        Integer dayIndex,
        @Size(max = 16, message = "日期格式过长")
        String expenseDate,
        @NotBlank(message = "请选择消费分类")
        @Size(max = 32, message = "分类名称过长")
        String category,
        @NotBlank(message = "请填写消费项目名称")
        @Size(max = 160, message = "项目名称不能超过 160 个字符")
        String title,
        @NotNull(message = "请填写消费金额")
        @DecimalMin(value = "0.00", message = "消费金额不能为负数")
        @Digits(integer = 12, fraction = 2, message = "金额最多 12 位整数和 2 位小数")
        BigDecimal amount,
        @Size(max = 500, message = "备注不能超过 500 个字符")
        String note,
        @Size(max = 64, message = "付款人名称过长")
        String payerName,
        @Size(max = 500, message = "分摊人列表过长")
        String splitMembers
) {
    public TripExpenseRequest(Integer dayIndex, String expenseDate, String category,
                              String title, BigDecimal amount, String note) {
        this(dayIndex, expenseDate, category, title, amount, note, null, null);
    }
}
