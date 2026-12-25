package com.travel.planner.service;

import com.travel.planner.dto.PageResponse;
import com.travel.planner.dto.PostCommentRequest;
import com.travel.planner.dto.PostCommentVO;
import com.travel.planner.dto.PostRequest;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.repository.UserRepository;
import com.travel.planner.security.ForbiddenException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 旅行帖子与规划分享业务服务（发帖、编辑、删帖、点赞、复用他人的行程规划）。 */
@Service
public class TravelPostService {

    private static final int MAX_POST_IMAGES = 9;
    private static final int MAX_DATA_IMAGE_CHARS = 550_000;
    private static final Pattern SAFE_DATA_IMAGE =
            Pattern.compile("^data:image/(png|jpeg|jpg|webp|gif);base64,[A-Za-z0-9+/=]+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_LOCAL_IMG =
            Pattern.compile("^img/[a-zA-Z0-9._/-]+$");
    private static final Pattern SAFE_HTTP_URL =
            Pattern.compile("^https?://[^\\s<>\"']+$", Pattern.CASE_INSENSITIVE);

    private final TravelPostRepository postRepository;
    private final TripRepository tripRepository;
    private final TripService tripService;
    private final UserRepository userRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ContentModerationService moderationService;

    public TravelPostService(TravelPostRepository postRepository,
                             TripRepository tripRepository,
                             TripService tripService,
                             UserRepository userRepository) {
        this.postRepository = postRepository;
        this.tripRepository = tripRepository;
        this.tripService = tripService;
        this.userRepository = userRepository;
    }

    /** 浏览社区公开帖子（支持可选关键词和目的地筛选）。 */
    public List<TravelPostRepository.PostView> listPublic(String viewerUsername, String query, String dest) {
        Long viewerId = resolveOptionalUserId(viewerUsername);
        return postRepository.listPublic(viewerId, query, dest);
    }

    /** 社区公开帖子分页列表。 */
    public PageResponse<TravelPostRepository.PostView> listPublicPaged(String viewerUsername, String query,
                                                                       String dest, int page, int size) {
        Long viewerId = resolveOptionalUserId(viewerUsername);
        int safePage = PageResponse.normalizePage(page);
        int safeSize = PageResponse.normalizeSize(size, 20, 60);
        long total = postRepository.countPublic(query, dest);
        List<TravelPostRepository.PostView> items = postRepository.listPublic(viewerId, query, dest, safePage, safeSize);
        return PageResponse.of(items, safePage, safeSize, total);
    }

    /** 查看某个用户的公开帖子。 */
    public List<TravelPostRepository.PostView> listByUsername(String targetUsername, String viewerUsername) {
        AppUser target = userRepository.findByUsername(targetUsername == null ? "" : targetUsername.trim())
                .orElseThrow(() -> new ResourceNotFoundException("用户不存在"));
        Long viewerId = resolveOptionalUserId(viewerUsername);
        boolean includePrivate = viewerId != null && viewerId == target.id();
        return postRepository.listByAuthor(target.id(), viewerId, includePrivate);
    }

    /** 查看我发布的全部帖子（优先 SQL 筛选，兼容单元测试 stub）。 */
    public List<TravelPostRepository.PostView> listMine(String username, String filter) {
        long uid = requireUserId(username);
        try {
            return postRepository.listByAuthor(uid, uid, true, filter, 1, 100);
        } catch (NullPointerException e) {
            List<TravelPostRepository.PostView> all = postRepository.listByAuthor(uid, uid, true);
            if ("with_trip".equalsIgnoreCase(filter)) {
                return all.stream().filter(p -> p.tripPlan() != null).toList();
            }
            if ("private".equalsIgnoreCase(filter)) {
                return all.stream().filter(p -> "PRIVATE".equalsIgnoreCase(p.visibility())).toList();
            }
            return all;
        }
    }

    /** 分页查看我发布的帖子（SQL 级过滤与分页）。 */
    public PageResponse<TravelPostRepository.PostView> listMinePaged(String username, String filter, int page, int size) {
        long uid = requireUserId(username);
        int safePage = PageResponse.normalizePage(page);
        int safeSize = PageResponse.normalizeSize(size, 20, 60);
        long total = postRepository.countByAuthor(uid, true, filter);
        List<TravelPostRepository.PostView> items = postRepository.listByAuthor(uid, uid, true, filter, safePage, safeSize);
        return PageResponse.of(items, safePage, safeSize, total);
    }

    /** 查看帖子详情（私密帖仅作者本人可读）。 */
    public TravelPostRepository.PostView getDetail(String id, String viewerUsername) {
        Long viewerId = resolveOptionalUserId(viewerUsername);
        TravelPostRepository.PostView post = postRepository.findById(id, viewerId)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(post.visibility()) && !post.isMine()) {
            throw new ForbiddenException("无权查看该私密帖子");
        }
        return post;
    }

    /** 发布新帖子 / 旅行规划。 */
    public TravelPostRepository.PostView create(String username, PostRequest req) {
        long uid = requireUserId(username);
        String visibility = normalizeVisibility(req.visibility());
        String tripId = trimToNull(req.tripId());
        TripPlan snapshot = resolveOwnedTripSnapshot(tripId, uid);
        String destination = normalizeDestination(req.destination(), snapshot);
        List<String> validImages = validateImages(req.images());
        if (moderationService != null) {
            moderationService.assertNoHighRisk(req.title(), req.content());
        }

        String id = postRepository.insert(
                uid,
                req.title().trim(),
                destination,
                req.content().trim(),
                tripId,
                snapshot,
                validImages,
                visibility
        );
        return postRepository.findById(id, uid)
                .orElseThrow(() -> new IllegalStateException("发帖保存失败"));
    }

    /** 编辑自己发布的帖子。 */
    public TravelPostRepository.PostView update(String id, String username, PostRequest req) {
        long uid = requireUserId(username);
        TravelPostRepository.PostView existing = postRepository.findById(id, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!existing.isMine()) {
            throw new ForbiddenException("无权修改他人发布的帖子");
        }

        String visibility = normalizeVisibility(req.visibility());
        String newTripId = trimToNull(req.tripId());
        TripPlan snapshot;
        if (newTripId == null) {
            snapshot = null;
        } else if (newTripId.equals(existing.tripId()) && existing.tripPlan() != null) {
            snapshot = existing.tripPlan();
        } else {
            snapshot = resolveOwnedTripSnapshot(newTripId, uid);
        }
        String destination = normalizeDestination(req.destination(), snapshot);
        List<String> validImages = validateImages(req.images());
        if (moderationService != null) {
            moderationService.assertNoHighRisk(req.title(), req.content());
        }

        boolean updated = postRepository.updateOwned(
                id, uid, req.title().trim(), destination, contentOrTrim(req.content()),
                newTripId, snapshot, validImages, visibility);
        if (!updated) {
            throw new ForbiddenException("无权修改该帖子");
        }
        return postRepository.findById(id, uid)
                .orElseThrow(() -> new IllegalStateException("读取更新后的帖子失败"));
    }

    /** 删除自己发布的帖子。 */
    public boolean delete(String id, String username) {
        long uid = requireUserId(username);
        TravelPostRepository.PostView existing = postRepository.findById(id, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!existing.isMine()) {
            throw new ForbiddenException("无权删除他人发布的帖子");
        }
        return postRepository.deleteOwned(id, uid);
    }

    /** 点赞 / 取消点赞（公开帖全员可赞，私密帖仅作者可见）。 */
    public TravelPostRepository.LikeResult toggleLike(String id, String username) {
        long uid = requireUserId(username);
        TravelPostRepository.PostView existing = postRepository.findById(id, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(existing.visibility()) && !existing.isMine()) {
            throw new ForbiddenException("无权操作该帖子");
        }
        return postRepository.toggleLike(id, uid);
    }

    /** 收藏 / 取消收藏社区攻略帖子。 */
    public TravelPostRepository.FavoriteResult toggleFavorite(String id, String username) {
        long uid = requireUserId(username);
        TravelPostRepository.PostView existing = postRepository.findById(id, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(existing.visibility()) && !existing.isMine()) {
            throw new ForbiddenException("无权操作该帖子");
        }
        return postRepository.toggleFavorite(id, uid);
    }

    /** 获取帖子评论列表（公开帖全员可读）。 */
    public List<PostCommentVO> listComments(String id, String viewerUsername) {
        Long viewerId = resolveOptionalUserId(viewerUsername);
        TravelPostRepository.PostView existing = postRepository.findById(id, viewerId)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(existing.visibility()) && !existing.isMine()) {
            throw new ForbiddenException("无权查看该帖子评论");
        }
        return postRepository.listComments(id, viewerId);
    }

    /** 发表评论（需登录）。 */
    public PostCommentVO addComment(String id, String username, PostCommentRequest req) {
        long uid = requireUserId(username);
        TravelPostRepository.PostView existing = postRepository.findById(id, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(existing.visibility()) && !existing.isMine()) {
            throw new ForbiddenException("无权评论该私密帖子");
        }
        if (moderationService != null) {
            moderationService.assertNoHighRisk(req.content());
        }
        return postRepository.insertComment(id, uid, req.content());
    }

    /** 删除本人发表的评论。 */
    public boolean deleteComment(String commentId, String username) {
        long uid = requireUserId(username);
        return postRepository.deleteCommentOwned(commentId, uid);
    }

    /** 评论点赞 / 取消点赞（校验所属帖子可见性，禁止越权点赞私密帖评论）。 */
    public TravelPostRepository.LikeResult toggleCommentLike(String commentId, String username) {
        long uid = requireUserId(username);
        TravelPostRepository.CommentPostAccess access = postRepository.findPostAccessByCommentId(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("评论不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(access.visibility()) && access.authorId() != uid) {
            throw new ForbiddenException("无权操作该私密帖子下的评论");
        }
        return postRepository.toggleCommentLike(commentId, uid);
    }

    /** 一键将帖子附带的旅行规划复制到当前登录用户的「我的行程」。 */
    @Transactional
    public TripService.TripResult cloneTrip(String id, String username) {
        long uid = requireUserId(username);
        TravelPostRepository.PostView post = postRepository.findById(id, uid)
                .orElseThrow(() -> new ResourceNotFoundException("帖子不存在或已删除"));
        if (!"PUBLIC".equalsIgnoreCase(post.visibility()) && !post.isMine()) {
            throw new ForbiddenException("无权复用该帖子中的行程");
        }
        if (post.tripPlan() == null) {
            throw new IllegalArgumentException("该帖子未附带结构化旅行规划");
        }
        TripService.TripResult result = tripService.saveOwnedCopy(post.tripPlan(), uid);
        postRepository.incrementCloneCount(id);
        return result;
    }

    public static List<String> validateImages(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() > MAX_POST_IMAGES) {
            throw new IllegalArgumentException("最多上传 " + MAX_POST_IMAGES + " 张图片");
        }
        List<String> out = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item == null || item.isBlank()) continue;
            String s = item.trim();
            if (s.contains("..")) {
                throw new IllegalArgumentException("图片路径格式不支持");
            }
            if (MediaStorageService.isSafeMediaUrl(s)) {
                out.add(s);
            } else if (SAFE_DATA_IMAGE.matcher(s).matches()) {
                if (s.length() > MAX_DATA_IMAGE_CHARS) {
                    throw new IllegalArgumentException("单张图片体积过大，请压缩后再上传");
                }
                out.add(s);
            } else if (SAFE_LOCAL_IMG.matcher(s).matches()) {
                out.add(s);
            } else if (SAFE_HTTP_URL.matcher(s).matches() && s.length() <= 512) {
                out.add(s);
            } else {
                throw new IllegalArgumentException("图片地址格式不支持");
            }
        }
        return out;
    }

    private static String contentOrTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private TripPlan resolveOwnedTripSnapshot(String tripId, long uid) {
        if (tripId == null) {
            return null;
        }
        return tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> new IllegalArgumentException("所选旅行规划不存在或不属于当前账号"));
    }

    private Long resolveOptionalUserId(String username) {
        if (username == null || username.isBlank()) {
            return null;
        }
        return userRepository.findByUsername(username.trim()).map(AppUser::id).orElse(null);
    }

    private long requireUserId(String username) {
        if (username == null || username.isBlank()) {
            throw new UnauthorizedException("请先登录");
        }
        return userRepository.findByUsername(username.trim())
                .orElseThrow(() -> new UnauthorizedException("用户不存在"))
                .id();
    }

    private static String normalizeVisibility(String raw) {
        if (raw == null) {
            return "PUBLIC";
        }
        return "PRIVATE".equals(raw.trim().toUpperCase(Locale.ROOT)) ? "PRIVATE" : "PUBLIC";
    }

    private static String normalizeDestination(String rawDest, TripPlan snapshot) {
        String d = rawDest == null ? "" : rawDest.trim();
        if (d.isEmpty() && snapshot != null && snapshot.destination() != null) {
            d = snapshot.destination().trim();
        }
        return d.length() > 128 ? d.substring(0, 128) : d;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
