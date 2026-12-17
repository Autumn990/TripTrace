package com.travel.planner.controller;

import com.travel.planner.dto.ProfileUpdateRequest;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.service.ProfileService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.Map;

/** 用户个人资料接口：查看/编辑资料、上传头像、公开主页及可缓存的头像图片端点。 */
@RestController
@RequestMapping("/api/profile")
public class ProfileController {

    private final ProfileService profileService;
    private final CurrentUser currentUser;

    public ProfileController(ProfileService profileService, CurrentUser currentUser) {
        this.profileService = profileService;
        this.currentUser = currentUser;
    }

    @GetMapping("/me")
    public Map<String, Object> myProfile() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return profileService.getMyProfile(u);
    }

    @PutMapping
    public Map<String, Object> update(@Valid @RequestBody ProfileUpdateRequest req) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return profileService.updateProfile(u, req);
    }

    @PostMapping("/avatar")
    public Map<String, Object> uploadAvatar(@RequestParam("file") MultipartFile file) {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return profileService.uploadAvatar(u, file);
    }

    @GetMapping("/user/{username}")
    public Map<String, Object> publicProfile(@PathVariable String username) {
        return profileService.getPublicProfile(username);
    }

    /** 可缓存的公开头像二进制端点（避免社区帖子列表接口内联 400KB Base64 字符串）。 */
    @GetMapping("/user/{username}/avatar")
    public ResponseEntity<byte[]> publicAvatar(@PathVariable String username) {
        ProfileService.AvatarBinary avatar = profileService.getPublicAvatarBinary(username);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(avatar.mediaType()))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .body(avatar.bytes());
    }
}
