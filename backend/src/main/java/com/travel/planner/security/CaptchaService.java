package com.travel.planner.security;

import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 图形验证码服务：生成 4 位 PNG 验证码（Base64 Data URL），服务端一次性校验并防重放。
 */
@Service
public class CaptchaService {

    private static final String CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final long TTL_MS = 5 * 60 * 1000L;
    private static final int MAX_ENTRIES = 2000;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, CaptchaEntry> store = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CaptchaEntry> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });

    public record CaptchaPayload(String captchaId, String image) {
    }

    private record CaptchaEntry(String code, long expiresAt) {
    }

    /** 生成一组新图形验证码并返回 id + base64 png。 */
    public CaptchaPayload generate() {
        String code = randomCode(4);
        String id = UUID.randomUUID().toString().replace("-", "");
        store.put(id, new CaptchaEntry(code, System.currentTimeMillis() + TTL_MS));
        return new CaptchaPayload(id, renderPngDataUrl(code));
    }

    /**
     * 校验并立即消费验证码（无论成功与否均删除，防止暴力猜测同一验证码）。
     */
    public void verifyOrThrow(String captchaId, String userCode) {
        if (captchaId == null || captchaId.isBlank() || userCode == null || userCode.isBlank()) {
            throw new IllegalArgumentException("请输入图形验证码");
        }
        CaptchaEntry entry = store.remove(captchaId.trim());
        if (entry == null || System.currentTimeMillis() > entry.expiresAt()) {
            throw new IllegalArgumentException("图形验证码已过期，请点击图片刷新");
        }
        if (!entry.code().equalsIgnoreCase(userCode.trim())) {
            throw new IllegalArgumentException("图形验证码不正确");
        }
    }

    private String randomCode(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(CHARS.charAt(random.nextInt(CHARS.length())));
        }
        return sb.toString();
    }

    private String renderPngDataUrl(String code) {
        int w = 124;
        int h = 40;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(247, 248, 250));
            g.fillRect(0, 0, w, h);

            // 轻度干扰线
            for (int i = 0; i < 6; i++) {
                g.setColor(new Color(180 + random.nextInt(45), 195 + random.nextInt(40), 190 + random.nextInt(45)));
                g.drawLine(random.nextInt(w), random.nextInt(h), random.nextInt(w), random.nextInt(h));
            }

            // 干扰点
            for (int i = 0; i < 36; i++) {
                g.setColor(new Color(150 + random.nextInt(70), 165 + random.nextInt(60), 160 + random.nextInt(60)));
                g.fillRect(random.nextInt(w), random.nextInt(h), 2, 2);
            }

            Font font = new Font(Font.SANS_SERIF, Font.BOLD, 24);
            g.setFont(font);
            Color[] palette = {
                    new Color(7, 150, 111),
                    new Color(5, 125, 92),
                    new Color(32, 33, 36),
                    new Color(15, 118, 110)
            };
            for (int i = 0; i < code.length(); i++) {
                g.setColor(palette[random.nextInt(palette.length)]);
                double angle = (random.nextDouble() - 0.5) * 0.35;
                int x = 16 + i * 24;
                int y = 28 + random.nextInt(4) - 2;
                g.rotate(angle, x, y);
                g.drawString(String.valueOf(code.charAt(i)), x, y);
                g.rotate(-angle, x, y);
            }
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", baos);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (IOException e) {
            throw new IllegalStateException("生成验证码图片失败", e);
        }
    }
}
