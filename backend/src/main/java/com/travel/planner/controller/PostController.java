package com.travel.planner.controller;

import com.travel.planner.dto.PageResponse;
import com.travel.planner.dto.PostCommentRequest;
import com.travel.planner.dto.PostCommentVO;
import com.travel.planner.dto.PostRequest;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.service.TravelPostService;
import com.travel.planner.service.TripService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 旅行帖子与规划分享接口：社区列表（含分页）/ 我的发布 / 发帖 / 编辑 / 删帖 / 点赞 / 复用规划。 */
@RestController
@RequestMapping("/api/posts")
public class PostController {

    private final TravelPostService postService;
    private final CurrentUser currentUser;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.planner.service.ContentReportService reportService;

    public PostController(TravelPostService postService, CurrentUser currentUser) {
        this.postService = postService;
        this.currentUser = currentUser;
    }

    @GetMapping
    public List<TravelPostRepository.PostView> listPublic(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String dest) {
        return postService.listPublic(currentUser.username().orElse(null), q, dest);
    }

    @GetMapping("/paged")
    public PageResponse<TravelPostRepository.PostView> listPublicPaged(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String dest,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return postService.listPublicPaged(currentUser.username().orElse(null), q, dest, page, size);
    }

    @GetMapping("/mine")
    public List<TravelPostRepository.PostView> mine(
            @RequestParam(required = false, defaultValue = "all") String filter) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.listMine(u, filter);
    }

    @GetMapping("/mine/paged")
    public PageResponse<TravelPostRepository.PostView> minePaged(
            @RequestParam(required = false, defaultValue = "all") String filter,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.listMinePaged(u, filter, page, size);
    }

    @GetMapping("/user/{username}")
    public List<TravelPostRepository.PostView> byUser(@PathVariable String username) {
        return postService.listByUsername(username, currentUser.username().orElse(null));
    }

    @GetMapping("/{id}")
    public TravelPostRepository.PostView detail(@PathVariable String id) {
        return postService.getDetail(id, currentUser.username().orElse(null));
    }

    @PostMapping
    public TravelPostRepository.PostView create(@Valid @RequestBody PostRequest req) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.create(u, req);
    }

    @PutMapping("/{id}")
    public TravelPostRepository.PostView update(@PathVariable String id, @Valid @RequestBody PostRequest req) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.update(id, u, req);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return Map.of("ok", postService.delete(id, u));
    }

    @PostMapping("/{id}/like")
    public TravelPostRepository.LikeResult toggleLike(@PathVariable String id) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.toggleLike(id, u);
    }

    @PostMapping("/{id}/favorite")
    public TravelPostRepository.FavoriteResult toggleFavorite(@PathVariable String id) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.toggleFavorite(id, u);
    }

    @GetMapping("/{id}/comments")
    public List<PostCommentVO> comments(@PathVariable String id) {
        return postService.listComments(id, currentUser.username().orElse(null));
    }

    @PostMapping("/{id}/comments")
    public PostCommentVO addComment(@PathVariable String id, @Valid @RequestBody PostCommentRequest req) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.addComment(id, u, req);
    }

    @DeleteMapping("/comments/{commentId}")
    public Map<String, Object> deleteComment(@PathVariable String commentId) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return Map.of("ok", postService.deleteComment(commentId, u));
    }

    @PostMapping("/comments/{commentId}/like")
    public TravelPostRepository.LikeResult toggleCommentLike(@PathVariable String commentId) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.toggleCommentLike(commentId, u);
    }

    @PostMapping("/{id}/clone-trip")
    public TripService.TripResult cloneTrip(@PathVariable String id) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return postService.cloneTrip(id, u);
    }

    @PostMapping("/{id}/report")
    public Map<String, Object> reportPost(@PathVariable String id, @RequestBody Map<String, Object> body) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        if (reportService == null) {
            throw new IllegalStateException("举报服务暂不可用");
        }
        String reason = body == null ? "" : String.valueOf(body.getOrDefault("reason", ""));
        String detail = body == null || body.get("detail") == null ? "" : String.valueOf(body.get("detail"));
        return reportService.reportPost(id, u, reason, detail);
    }

    @PostMapping("/comments/{commentId}/report")
    public Map<String, Object> reportComment(@PathVariable String commentId, @RequestBody Map<String, Object> body) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        if (reportService == null) {
            throw new IllegalStateException("举报服务暂不可用");
        }
        String reason = body == null ? "" : String.valueOf(body.getOrDefault("reason", ""));
        String detail = body == null || body.get("detail") == null ? "" : String.valueOf(body.get("detail"));
        return reportService.reportComment(commentId, u, reason, detail);
    }
}
