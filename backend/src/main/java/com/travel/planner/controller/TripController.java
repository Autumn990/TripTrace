package com.travel.planner.controller;

import com.travel.planner.dto.PageResponse;
import com.travel.planner.dto.TripDetailVO;
import com.travel.planner.dto.TripItemAppendRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripRenameRequest;
import com.travel.planner.dto.TripRequest;
import com.travel.planner.dto.TripSummaryVO;
import com.travel.planner.dto.TripUpdateRequest;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.service.IcsExportService;
import com.travel.planner.service.PdfExportService;
import com.travel.planner.service.TripService;
import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 行程规划核心接口：
 * - 新版标准 REST 契约：/api/trips/**（生成 / 手动创建 / 游客认领 / 分页摘要 / 统一详情 / 手动编辑重排 / 重命名 / 删除 / 导出）
 * - 兼容旧路径：/api/trip/**（平滑过渡，不破坏既有调用）
 */
@RestController
public class TripController {

    private final TripService tripService;
    private final PdfExportService pdfExportService;
    private final IcsExportService icsExportService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.planner.service.RouteOptimizationService routeOptimizationService;

    public TripController(TripService tripService,
                          PdfExportService pdfExportService,
                          IcsExportService icsExportService) {
        this.tripService = tripService;
        this.pdfExportService = pdfExportService;
        this.icsExportService = icsExportService;
    }

    /** AI 同步生成行程（兼容 /api/trip/generate 与标准 /api/trips/generate）。 */
    @PostMapping({"/api/trip/generate", "/api/trips/generate"})
    public TripService.TripResult generate(@Valid @RequestBody TripRequest request) {
        return tripService.generate(request);
    }

    /** 手动创建一份新行程（需登录）。 */
    @PostMapping("/api/trips")
    public TripDetailVO createManual(@Valid @RequestBody TripUpdateRequest request) {
        return tripService.createManual(request);
    }

    /** 登录用户认领保存游客临时行程。 */
    @PostMapping("/api/trips/claim/{guestId}")
    public TripDetailVO claimGuestTrip(@PathVariable String guestId) {
        return tripService.claimGuestTrip(guestId);
    }

    /** 标准分页行程摘要列表（不含整包 planJson）。 */
    @GetMapping("/api/trips")
    public PageResponse<TripSummaryVO> listTrips(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return tripService.listMinePaged(page, size);
    }

    /** 统一行程详情契约（支持登录属主与游客临时行程）。 */
    @GetMapping("/api/trips/{id}")
    public TripDetailVO detail(@PathVariable String id) {
        return tripService.getDetail(id);
    }

    /** 手动编辑行程（增删改景点、拖拽重排、调整时间与单项费用，服务端自动重算预算并校验）。 */
    @PutMapping({"/api/trips/{id}", "/api/trip/mine/{id}"})
    public TripDetailVO update(@PathVariable String id, @Valid @RequestBody TripUpdateRequest request) {
        return tripService.updateOwned(id, request);
    }

    /** 将收藏地点快速添加到指定行程的指定天/时段。 */
    @PostMapping("/api/trips/{id}/items")
    public TripDetailVO appendItem(@PathVariable String id, @Valid @RequestBody TripItemAppendRequest request) {
        return tripService.appendItemToDay(id, request);
    }

    /** 一键地理顺路重排（可选指定 dayIndex，默认重排全部天）。 */
    @PostMapping("/api/trips/{id}/optimize-route")
    public Map<String, Object> optimizeRoute(@PathVariable String id,
                                             @RequestBody(required = false) Map<String, Object> body) {
        if (routeOptimizationService == null) {
            throw new IllegalStateException("顺路重排服务暂不可用");
        }
        Integer dayIndex = null;
        if (body != null && body.get("dayIndex") instanceof Number n) {
            dayIndex = n.intValue();
        }
        return routeOptimizationService.optimize(id, dayIndex);
    }

    /** 重命名我的行程（同步更新冗余列与 plan_json.title）。 */
    @PatchMapping({"/api/trips/{id}", "/api/trip/mine/{id}"})
    public Map<String, Object> rename(@PathVariable String id, @Valid @RequestBody TripRenameRequest body) {
        boolean ok = tripService.renameMine(id, body.title().trim());
        return Map.of("ok", ok);
    }

    /** 删除我的行程（级联清理版本记录与防御性清理内存）。 */
    @DeleteMapping({"/api/trips/{id}", "/api/trip/mine/{id}"})
    public Map<String, Object> delete(@PathVariable String id) {
        boolean ok = tripService.deleteMine(id);
        return Map.of("ok", ok);
    }

    /** 兼容旧按 ID 查询行程。 */
    @GetMapping("/api/trip/{id}")
    public TripPlan get(@PathVariable String id) {
        return tripService.getPlan(id);
    }

    /** 兼容旧我的行程列表。 */
    @GetMapping("/api/trip/mine")
    public List<TripRepository.TripRow> mine() {
        return tripService.listMine();
    }

    /** 兼容旧回看我的某份行程。 */
    @GetMapping("/api/trip/mine/{id}")
    public TripPlan mineOne(@PathVariable String id) {
        return tripService.getOwned(id);
    }

    /** 导出 PDF 行程单。 */
    @GetMapping({"/api/trip/{id}/export", "/api/trips/{id}/export/pdf"})
    public ResponseEntity<byte[]> export(@PathVariable String id) throws Exception {
        TripPlan plan = tripService.getPlan(id);
        byte[] pdf = pdfExportService.export(plan);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("行程单-" + (plan.destination() == null ? id : plan.destination()) + ".pdf",
                        StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(pdf);
    }

    /** 导出符合 RFC 5545 的 .ics 日历文件。 */
    @GetMapping({"/api/trip/{id}/export-ics", "/api/trips/{id}/export/ics"})
    public ResponseEntity<byte[]> exportIcs(@PathVariable String id,
                                            @RequestParam(required = false) String startDate) {
        TripPlan plan = tripService.getPlan(id);
        String ics = icsExportService.export(plan, startDate);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "calendar", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("行程-" + (plan.destination() == null ? id : plan.destination()) + ".ics",
                        StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(ics.getBytes(StandardCharsets.UTF_8));
    }
}
