package com.travel.planner.controller;

import com.travel.planner.dto.FavoriteCreateRequest;
import com.travel.planner.dto.FavoriteUpdateRequest;
import com.travel.planner.dto.FavoriteVO;
import com.travel.planner.dto.PageResponse;
import com.travel.planner.service.FavoriteService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 收藏地点接口（严格经由 FavoriteService 分层，使用 @Valid DTO 与 VO 隔离）。 */
@RestController
@RequestMapping("/api/favorites")
public class FavoriteController {

    private final FavoriteService favoriteService;

    public FavoriteController(FavoriteService favoriteService) {
        this.favoriteService = favoriteService;
    }

    @GetMapping
    public List<FavoriteVO> list() {
        return favoriteService.listAll();
    }

    @GetMapping("/paged")
    public PageResponse<FavoriteVO> listPaged(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return favoriteService.listPaged(page, size);
    }

    @PostMapping
    public Map<String, Object> add(@Valid @RequestBody FavoriteCreateRequest req) {
        FavoriteVO created = favoriteService.add(req);
        if (created == null) {
            return Map.of("added", false);
        }
        return Map.of("added", true, "item", created);
    }

    @PatchMapping("/{id}")
    public FavoriteVO update(@PathVariable String id, @Valid @RequestBody FavoriteUpdateRequest req) {
        return favoriteService.update(id, req);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> remove(@PathVariable String id) {
        return Map.of("ok", favoriteService.remove(id));
    }
}
