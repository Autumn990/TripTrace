package com.travel.planner.controller;

import com.travel.planner.service.TripChecklistService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 行前预约与行李待办清单接口。 */
@RestController
@RequestMapping("/api/trips/{tripId}/checklist")
public class TripChecklistController {

    private final TripChecklistService checklistService;

    public TripChecklistController(TripChecklistService checklistService) {
        this.checklistService = checklistService;
    }

    @GetMapping
    public List<Map<String, Object>> list(@PathVariable String tripId) {
        return checklistService.listOrSeed(tripId);
    }

    @PostMapping
    public List<Map<String, Object>> add(@PathVariable String tripId, @RequestBody Map<String, Object> body) {
        String category = body == null || body.get("category") == null ? "行前准备" : String.valueOf(body.get("category"));
        String title = body == null || body.get("title") == null ? "" : String.valueOf(body.get("title"));
        return checklistService.addItem(tripId, category, title);
    }

    @PatchMapping("/{itemId}")
    public List<Map<String, Object>> update(@PathVariable String tripId,
                                            @PathVariable String itemId,
                                            @RequestBody Map<String, Object> body) {
        Boolean checked = (body != null && body.get("checked") instanceof Boolean b) ? b : null;
        String title = (body != null && body.get("title") != null) ? String.valueOf(body.get("title")) : null;
        String category = (body != null && body.get("category") != null) ? String.valueOf(body.get("category")) : null;
        return checklistService.updateItem(tripId, itemId, checked, title, category);
    }

    @DeleteMapping("/{itemId}")
    public List<Map<String, Object>> delete(@PathVariable String tripId, @PathVariable String itemId) {
        return checklistService.deleteItem(tripId, itemId);
    }
}
