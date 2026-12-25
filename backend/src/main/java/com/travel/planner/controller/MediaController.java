package com.travel.planner.controller;

import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.service.MediaStorageService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.Map;

/** 受控图片媒体接口：登录上传（去 EXIF 重编码 JPEG）、公开按哈希不可变缓存读取。 */
@RestController
@RequestMapping("/api/media")
public class MediaController {

    private final MediaStorageService mediaStorageService;
    private final CurrentUser currentUser;

    public MediaController(MediaStorageService mediaStorageService, CurrentUser currentUser) {
        this.mediaStorageService = mediaStorageService;
        this.currentUser = currentUser;
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) {
        currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return mediaStorageService.upload(file);
    }

    @GetMapping("/{filename}")
    public ResponseEntity<byte[]> read(@PathVariable String filename) {
        byte[] bytes = mediaStorageService.load(filename);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .body(bytes);
    }
}
