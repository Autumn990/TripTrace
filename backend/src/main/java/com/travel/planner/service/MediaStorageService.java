package com.travel.planner.service;

import com.travel.planner.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 服务端受控图片存储服务：验证并重编码为干净 JPEG，以 SHA-256 命名去重落盘。 */
@Service
public class MediaStorageService {

    public static final Pattern SAFE_MEDIA_URL = Pattern.compile("^/api/media/[a-f0-9]{32}\\.jpg$");
    public static final Pattern SAFE_MEDIA_FILENAME = Pattern.compile("^[a-f0-9]{32}\\.jpg$");

    private static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024;
    private static final int MAX_SIDE_PX = 1440;
    private static final int MAX_FILES = 5000;

    private final Path storageDir;

    public MediaStorageService(@Value("${travel.media.storage-dir:./data/uploads}") String storageDir) {
        this.storageDir = Path.of(storageDir).toAbsolutePath().normalize();
    }

    public Map<String, Object> upload(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的图片");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("图片大小不能超过 10MB");
        }
        BufferedImage src;
        try {
            src = ImageIO.read(file.getInputStream());
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取图片文件，请换一张图片重试");
        }
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) {
            throw new IllegalArgumentException("仅支持 PNG、JPG、JPEG、WEBP 或 GIF 图片格式");
        }
        return storeBufferedImage(src);
    }

    public Map<String, Object> storeBufferedImage(BufferedImage src) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        double scale = Math.min(1.0, (double) MAX_SIDE_PX / Math.max(srcW, srcH));
        int w = Math.max(1, (int) Math.round(srcW * scale));
        int h = Math.max(1, (int) Math.round(srcH * scale));

        BufferedImage clean = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = clean.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();

        byte[] jpegBytes;
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(clean, "jpg", baos);
            jpegBytes = baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("图片编码失败，请重试", e);
        }

        String hash = sha256Hex32(jpegBytes);
        String filename = hash + ".jpg";
        try {
            Files.createDirectories(storageDir);
            Path target = storageDir.resolve(filename).normalize();
            if (!target.startsWith(storageDir)) {
                throw new IllegalArgumentException("非法文件路径");
            }
            if (!Files.exists(target)) {
                try (Stream<Path> stream = Files.list(storageDir)) {
                    if (stream.count() >= MAX_FILES) {
                        throw new IllegalStateException("图片存储空间已达上限，请联系管理员清理");
                    }
                }
                Files.write(target, jpegBytes);
            }
        } catch (IOException e) {
            throw new IllegalStateException("图片保存失败，请重试", e);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", "/api/media/" + filename);
        out.put("filename", filename);
        out.put("width", w);
        out.put("height", h);
        out.put("size", jpegBytes.length);
        return out;
    }

    public byte[] load(String filename) {
        if (filename == null || !SAFE_MEDIA_FILENAME.matcher(filename).matches()) {
            throw new IllegalArgumentException("非法的图片文件名");
        }
        Path target = storageDir.resolve(filename).normalize();
        if (!target.startsWith(storageDir) || !Files.isRegularFile(target)) {
            throw new ResourceNotFoundException("图片不存在");
        }
        try {
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new IllegalStateException("读取图片失败", e);
        }
    }

    public static boolean isSafeMediaUrl(String raw) {
        return raw != null && SAFE_MEDIA_URL.matcher(raw.trim()).matches();
    }

    private static String sha256Hex32(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException("无法计算文件校验摘要", e);
        }
    }
}
