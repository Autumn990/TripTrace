package com.travel.planner.service;

import com.travel.planner.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 服务端受控图片存储服务：安全防解压炸弹校验并重编码为干净 JPEG，以 SHA-256 命名原子去重落盘。 */
@Service
public class MediaStorageService {

    public static final Pattern SAFE_MEDIA_URL = Pattern.compile("^/api/media/[a-f0-9]{32}\\.jpg$");
    public static final Pattern SAFE_MEDIA_FILENAME = Pattern.compile("^[a-f0-9]{32}\\.jpg$");

    private static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024;
    private static final int MAX_DIMENSION = 8192;
    private static final long MAX_PIXELS = 25_000_000L;
    private static final int MAX_SIDE_PX = 1440;
    private static final int MAX_FILES = 5000;

    private final Path storageDir;

    public MediaStorageService(@Value("${travel.media.storage-dir:./data/uploads}") String storageDir) {
        this.storageDir = Path.of(storageDir).toAbsolutePath().normalize();
    }

    /**
     * 安全读取图片：在真正分配像素缓冲区之前先通过 ImageReader 检查宽高与总像素上限，
     * 防止小体积超高分辨率图片（解压炸弹）导致 JVM OOM。
     */
    public static BufferedImage readImageSafely(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        try (ImageInputStream iis = ImageIO.createImageInputStream(in)) {
            if (iis == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > MAX_DIMENSION || h > MAX_DIMENSION
                        || (long) w * (long) h > MAX_PIXELS) {
                    throw new IllegalArgumentException("图片分辨率超限（单边最大 8192px 且总像素不超过 2500 万）");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    public Map<String, Object> upload(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的图片");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("图片大小不能超过 10MB");
        }
        BufferedImage src;
        try (InputStream in = file.getInputStream()) {
            src = readImageSafely(in);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取图片文件，请换一张图片重试");
        }
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) {
            throw new IllegalArgumentException("仅支持 PNG、JPG、JPEG、WEBP 或 GIF 图片格式");
        }
        return storeBufferedImage(src);
    }

    /** 将受控下载的原始图片字节安全解码并重编码落盘至媒体存储目录。 */
    public Map<String, Object> storeImageBytes(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IllegalArgumentException("图片内容为空");
        }
        if (rawBytes.length > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("图片大小不能超过 10MB");
        }
        BufferedImage src;
        try (ByteArrayInputStream bais = new ByteArrayInputStream(rawBytes)) {
            src = readImageSafely(bais);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取图片内容");
        }
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) {
            throw new IllegalArgumentException("不支持的图片格式");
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
                Path tmp = Files.createTempFile(storageDir, "upload-", ".tmp");
                try {
                    Files.write(tmp, jpegBytes);
                    try {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(tmp);
                }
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
