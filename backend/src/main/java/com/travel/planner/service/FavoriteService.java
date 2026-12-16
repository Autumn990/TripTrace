package com.travel.planner.service;

import com.travel.planner.dto.FavoriteCreateRequest;
import com.travel.planner.dto.FavoriteUpdateRequest;
import com.travel.planner.dto.FavoriteVO;
import com.travel.planner.dto.PageResponse;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.FavoriteRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

/** 收藏地点业务服务（隔离 Controller 与 Repository，支持分类/评分/标签与分页）。 */
@Service
public class FavoriteService {

    private final FavoriteRepository favoriteRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;

    public FavoriteService(FavoriteRepository favoriteRepository,
                           CurrentUser currentUser,
                           AuthService authService) {
        this.favoriteRepository = favoriteRepository;
        this.currentUser = currentUser;
        this.authService = authService;
    }

    public List<FavoriteVO> listAll() {
        long uid = requireUserId();
        return favoriteRepository.listByOwner(uid).stream().map(FavoriteService::toVo).toList();
    }

    public PageResponse<FavoriteVO> listPaged(int page, int size) {
        long uid = requireUserId();
        int safePage = PageResponse.normalizePage(page);
        int safeSize = PageResponse.normalizeSize(size, 20, 100);
        long total = favoriteRepository.countByOwner(uid);
        List<FavoriteVO> items = favoriteRepository.listByOwner(uid, safePage, safeSize)
                .stream().map(FavoriteService::toVo).toList();
        return PageResponse.of(items, safePage, safeSize, total);
    }

    public FavoriteVO add(FavoriteCreateRequest req) {
        long uid = requireUserId();
        String tagStr = req.tags() == null ? ""
                : req.tags().stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .limit(8)
                .reduce((a, b) -> a + "," + b)
                .orElse("");
        FavoriteRepository.FavoriteRow created = favoriteRepository.insertIfAbsent(
                uid,
                req.name(),
                req.location() == null ? "" : req.location(),
                req.dest() == null ? "" : req.dest(),
                req.note() == null ? "" : req.note(),
                req.category() == null ? "" : req.category(),
                req.rating(),
                tagStr,
                req.openingHours() == null ? "" : req.openingHours(),
                req.ticketInfo() == null ? "" : req.ticketInfo(),
                req.lng(),
                req.lat());
        return created == null ? null : toVo(created);
    }

    public FavoriteVO update(String id, FavoriteUpdateRequest req) {
        long uid = requireUserId();
        FavoriteRepository.FavoriteRow existing = favoriteRepository.findOwned(uid, id)
                .orElseThrow(() -> new ResourceNotFoundException("收藏地点不存在"));
        String nextNote = req.note() != null ? req.note().trim() : existing.note();
        String nextOh = req.openingHours() != null ? req.openingHours().trim() : existing.openingHours();
        String nextTk = req.ticketInfo() != null ? req.ticketInfo().trim() : existing.ticketInfo();
        String nextCat = req.category() != null ? req.category().trim() : existing.category();
        Double nextRating = req.rating() != null ? req.rating() : existing.rating();
        String nextTags = req.tags() != null
                ? req.tags().stream().filter(s -> s != null && !s.isBlank()).map(String::trim).distinct().limit(8)
                .reduce((a, b) -> a + "," + b).orElse("")
                : existing.tags();
        Double nextLng = req.lng() != null ? req.lng() : existing.lng();
        Double nextLat = req.lat() != null ? req.lat() : existing.lat();
        favoriteRepository.updateOwned(uid, id, nextNote, nextOh, nextTk, nextCat, nextRating, nextTags, nextLng, nextLat);
        return favoriteRepository.findOwned(uid, id).map(FavoriteService::toVo).orElseThrow();
    }

    public boolean remove(String id) {
        return favoriteRepository.deleteOwned(requireUserId(), id);
    }

    private long requireUserId() {
        String username = currentUser.username()
                .orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(username);
    }

    private static FavoriteVO toVo(FavoriteRepository.FavoriteRow row) {
        List<String> tagList = (row.tags() == null || row.tags().isBlank())
                ? List.of()
                : Arrays.stream(row.tags().split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        return new FavoriteVO(
                row.id(),
                row.name(),
                row.location(),
                row.dest(),
                row.note(),
                row.category() == null ? "" : row.category(),
                row.rating(),
                tagList,
                row.openingHours() == null ? "" : row.openingHours(),
                row.ticketInfo() == null ? "" : row.ticketInfo(),
                row.lng(),
                row.lat(),
                row.addedAt());
    }
}
