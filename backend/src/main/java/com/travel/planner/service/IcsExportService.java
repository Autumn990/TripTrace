package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * RFC 5545 标准 .ics 日历导出服务：
 * - 必填字段 DTSTAMP / UID（UUID 零冲突）/ DTSTART / DTEND 齐全，确保 Apple/Google/Outlook 日历正常导入；
 * - 优先使用入参 startDate，其次回退至 plan.startDate()，仍缺失时默认取次日；
 * - 兼容跨午夜夜间活动（如 22:00-01:00）。
 */
@Service
public class IcsExportService {

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final DateTimeFormatter UTC_DT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 生成合规 .ics 文本。 */
    public String export(TripPlan plan, String startDate) {
        LocalDate start = parseDate(startDate);
        if (start == null && plan != null) {
            start = parseDate(plan.startDate());
        }
        if (start == null) {
            start = LocalDate.now().plusDays(1);
        }
        String dtStamp = UTC_DT.format(Instant.now());

        StringBuilder sb = new StringBuilder();
        sb.append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ai-travel-planner//Trip//CN\r\n");
        sb.append("CALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\n");
        sb.append("X-WR-CALNAME:").append(escape(plan == null || plan.title() == null ? "旅游行程" : plan.title())).append("\r\n");
        int n = 0;
        if (plan != null && plan.dayPlans() != null) {
            for (TripPlan.DayPlan day : plan.dayPlans()) {
                if (day == null || day.items() == null) {
                    continue;
                }
                int dayIndex = day.dayIndex() == null ? ++n : day.dayIndex();
                LocalDate date = start.plusDays(Math.max(0, dayIndex - 1L));
                for (TripPlan.Item item : day.items()) {
                    if (item == null || item.title() == null || item.title().isBlank()) {
                        continue;
                    }
                    sb.append("BEGIN:VEVENT\r\n");
                    sb.append("UID:").append("trip-").append(UUID.randomUUID()).append("@ai-travel-planner\r\n");
                    sb.append("DTSTAMP:").append(dtStamp).append("\r\n");
                    long[] times = ValidationService.parseInterval(item.time());
                    if (times != null) {
                        LocalDateTime from = date.atStartOfDay().plusSeconds(times[0]);
                        LocalDateTime to = date.atStartOfDay().plusSeconds(times[1]);
                        sb.append("DTSTART:").append(from.format(DT)).append("\r\n");
                        sb.append("DTEND:").append(to.format(DT)).append("\r\n");
                    } else {
                        sb.append("DTSTART;VALUE=DATE:").append(date.format(DAY)).append("\r\n");
                        sb.append("DTEND;VALUE=DATE:").append(date.plusDays(1).format(DAY)).append("\r\n");
                    }
                    sb.append("SUMMARY:").append(escape(item.title())).append("\r\n");
                    List<String> desc = new ArrayList<>();
                    if (item.description() != null && !item.description().isBlank()) {
                        desc.add(item.description());
                    }
                    if (item.location() != null && !item.location().isBlank()) {
                        desc.add("位置: " + item.location());
                    }
                    if (!desc.isEmpty()) {
                        sb.append("DESCRIPTION:").append(escape(String.join(" | ", desc))).append("\r\n");
                    }
                    if (item.location() != null && !item.location().isBlank()) {
                        sb.append("LOCATION:").append(escape(item.location())).append("\r\n");
                    }
                    sb.append("END:VEVENT\r\n");
                }
            }
        }
        sb.append("END:VCALENDAR\r\n");
        return sb.toString();
    }

    private LocalDate parseDate(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** RFC5545 文本转义：逗号/分号/反斜杠/换行。 */
    private String escape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
                .replace("\r\n", "\\n").replace("\n", "\\n");
    }
}
