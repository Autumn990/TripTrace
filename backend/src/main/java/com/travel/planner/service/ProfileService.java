package com.travel.planner.service;

import com.travel.planner.dto.ProfileUpdateRequest;
import com.travel.planner.model.AppUser;
import com.travel.planner.repository.FavoriteRepository;
import com.travel.planner.repository.TravelPostRepository;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** 用户个人资料服务：头像上传处理、资料校验更新、公开主页资料查询。 */
@Service
public class ProfileService {

    private static final long MAX_AVATAR_BYTES = 5L * 1024 * 1024;
    private static final int AVATAR_SIZE = 240;
    private static final Pattern SAFE_DATA_IMAGE =
            Pattern.compile("^data:image/(png|jpeg|jpg|webp|gif);base64,[A-Za-z0-9+/=]+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_LOCAL_IMG =
            Pattern.compile("^img/[a-zA-Z0-9._-]+$");
    private static final Pattern SAFE_HTTP_URL =
            Pattern.compile("^https?://[^\\s<>\"']+$", Pattern.CASE_INSENSITIVE);

    private final UserRepository userRepository;
    private final TravelPostRepository postRepository;
    private final TripRepository tripRepository;
    private final FavoriteRepository favoriteRepository;
    private MediaStorageService mediaStorageService;

    public ProfileService(UserRepository userRepository,
                          TravelPostRepository postRepository,
                          TripRepository tripRepository,
                          FavoriteRepository favoriteRepository) {
        this.userRepository = userRepository;
        this.postRepository = postRepository;
        this.tripRepository = tripRepository;
        this.favoriteRepository = favoriteRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMediaStorageService(MediaStorageService mediaStorageService) {
        this.mediaStorageService = mediaStorageService;
    }

    /** 当前用户完整资料与统计信息（统计数使用 COUNT(*) 而非加载全表大字段）。 */
    public Map<String, Object> getMyProfile(String username) {
        AppUser user = requireUser(username);
        Map<String, Object> out = toPublicProfileMap(user);
        out.put("securityConfigured", user.hasSecurityQuestion());
        out.put("securityQuestion", user.hasSecurityQuestion() ? user.securityQuestion() : "");
        out.put("postCount", postRepository.countByAuthor(user.id(), true));
        out.put("tripCount", safeCountTrips(user.id()));
        out.put("favoriteCount", safeCountFavorites(user.id()));
        return out;
    }

    private long safeCountTrips(long userId) {
        try {
            return tripRepository.countByOwner(userId);
        } catch (NullPointerException e) {
            return tripRepository.listByOwner(userId).size();
        }
    }

    private long safeCountFavorites(long userId) {
        try {
            return favoriteRepository.countByOwner(userId);
        } catch (NullPointerException e) {
            return favoriteRepository.listByOwner(userId).size();
        }
    }

    public record AvatarBinary(byte[] bytes, String mediaType) {
    }

    /** 按用户名读取 Base64 头像二进制（供社区列表按 URL 缓存加载，避免列表接口内联 400KB 字符串）。 */
    public AvatarBinary getPublicAvatarBinary(String username) {
        AppUser user = userRepository.findByUsername(username == null ? "" : username.trim())
                .orElseThrow(() -> new com.travel.planner.exception.ResourceNotFoundException("用户不存在"));
        String url = user.avatarUrl();
        if (url == null || !url.startsWith("data:image/")) {
            throw new com.travel.planner.exception.ResourceNotFoundException("该用户未上传自定义头像");
        }
        int comma = url.indexOf(',');
        int semi = url.indexOf(';');
        if (comma < 0 || semi < 0 || semi > comma) {
            throw new com.travel.planner.exception.ResourceNotFoundException("头像数据格式无效");
        }
        String mediaType = url.substring("data:".length(), semi);
        byte[] bytes = Base64.getDecoder().decode(url.substring(comma + 1));
        return new AvatarBinary(bytes, mediaType);
    }

    /** 他人公开主页资料（不含密保、密码或私密数据）。 */
    public Map<String, Object> getPublicProfile(String username) {
        AppUser user = userRepository.findByUsername(username == null ? "" : username.trim())
                .orElseThrow(() -> new com.travel.planner.exception.ResourceNotFoundException("用户不存在"));
        Map<String, Object> out = toPublicProfileMap(user);
        out.put("postCount", postRepository.countByAuthor(user.id(), false));
        return out;
    }

    /** 更新当前用户资料（头像、昵称、个人签名、个人简介）。 */
    public Map<String, Object> updateProfile(String username, ProfileUpdateRequest req) {
        AppUser existing = requireUser(username);
        String nickname = normalizeText(req.nickname(), 64);
        String signature = normalizeText(req.signature(), 160);
        String bio = normalizeText(req.bio(), 1000);
        String avatarUrl = req.avatarUrl() == null
                ? existing.avatarUrl()
                : validateAvatarUrl(req.avatarUrl());

        userRepository.updateProfile(existing.username(), nickname, avatarUrl, signature, bio);
        return getMyProfile(existing.username());
    }

    /** 上传并居中裁剪压缩用户头像（优先通过 MediaStorageService 落盘返回受控 URL，避免 Base64 膨胀数据库）。 */
    public Map<String, Object> uploadAvatar(String username, MultipartFile file) {
        AppUser user = requireUser(username);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的头像图片");
        }
        if (file.getSize() > MAX_AVATAR_BYTES) {
            throw new IllegalArgumentException("头像图片不能超过 5MB");
        }
        BufferedImage src;
        try (var in = file.getInputStream()) {
            src = MediaStorageService.readImageSafely(in);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取图片文件，请换一张图片重试");
        }
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) {
            throw new IllegalArgumentException("仅支持 PNG、JPG、JPEG、WEBP 或 GIF 图片格式");
        }

        String avatarUrl;
        if (mediaStorageService != null) {
            BufferedImage cropped = cropAvatarSquare(src);
            Map<String, Object> stored = mediaStorageService.storeBufferedImage(cropped);
            avatarUrl = String.valueOf(stored.get("url"));
        } else {
            avatarUrl = cropAndEncodeJpeg(src);
        }
        userRepository.updateAvatar(user.username(), avatarUrl);
        return Map.of("avatarUrl", avatarUrl);
    }

    public static String validateAvatarUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (MediaStorageService.isSafeMediaUrl(s)) {
            return s;
        }
        if (SAFE_DATA_IMAGE.matcher(s).matches()) {
            if (s.length() > 380_000) {
                throw new IllegalArgumentException("头像图片编码过大，请选择更小的图片");
            }
            return s;
        }
        if (SAFE_LOCAL_IMG.matcher(s).matches()) {
            return s;
        }
        if (SAFE_HTTP_URL.matcher(s).matches() && s.length() <= 512) {
            return s;
        }
        throw new IllegalArgumentException("头像地址格式不支持");
    }

    private static BufferedImage cropAvatarSquare(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int side = Math.min(w, h);
        int x = (w - side) / 2;
        int y = (h - side) / 2;
        BufferedImage cropped = src.getSubimage(x, y, side, side);

        BufferedImage target = new BufferedImage(AVATAR_SIZE, AVATAR_SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, AVATAR_SIZE, AVATAR_SIZE);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(cropped, 0, 0, AVATAR_SIZE, AVATAR_SIZE, null);
        g.dispose();
        return target;
    }

    private static String cropAndEncodeJpeg(BufferedImage src) {
        BufferedImage target = cropAvatarSquare(src);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(target, "jpg", baos);
            return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (IOException e) {
            throw new IllegalStateException("头像处理失败，请重试", e);
        }
    }

    private AppUser requireUser(String username) {
        if (username == null || username.isBlank()) {
            throw new com.travel.planner.exception.UnauthorizedException("请先登录");
        }
        return userRepository.findByUsername(username.trim())
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
    }

    private static Map<String, Object> toPublicProfileMap(AppUser user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("username", user.username());
        out.put("nickname", user.nickname() == null ? "" : user.nickname());
        out.put("displayName", user.displayName());
        out.put("avatarUrl", user.avatarUrl() == null ? "" : user.avatarUrl());
        out.put("signature", user.signature() == null ? "" : user.signature());
        out.put("bio", user.bio() == null ? "" : user.bio());
        return out;
    }

    private static String normalizeText(String s, int maxLen) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return null;
        }
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
