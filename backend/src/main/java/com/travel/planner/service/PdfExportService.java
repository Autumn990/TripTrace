package com.travel.planner.service;

import com.travel.planner.dto.TripPlan;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 行程单导出（PDFBox）。
 * 中文字体加载顺序：classpath 自带字体 -> Windows 系统字体 -> macOS/Linux 常见字体。
 *
 * <p>依赖 Apache PDFBox 3.x（含其 FontBox 子模块的 TrueTypeCollection / TrueTypeFont）：
 * 负责 PDF 文档构建（PDDocument / PDPage / PDPageContentStream）与 TrueType 字体解析嵌入。
 * <p>PDF 标准内置的 14 种字体不含中文字形，必须把中文字体以子集方式嵌入文件本体，
 * 接收方在没装中文字体的机器上也能正常阅读——这是本类大量代码围绕"字体"展开的原因。
 * <p>排版能力由内部类 {@link Writer} 提供：逐字符按字体真实字宽换行、触底自动分页。
 */
@Service
public class PdfExportService {

    // 排版常量，单位为 PDF 用户空间（1 单位 = 1/72 英寸）：左右页边距 50pt；
    // A4 宽约 595pt，正文可用宽度 USABLE_WIDTH = 页宽 - 左右边距。
    private static final float MARGIN = 50f;
    private static final float PAGE_WIDTH = PDRectangle.A4.getWidth();
    private static final float USABLE_WIDTH = PAGE_WIDTH - MARGIN * 2;

    /**
     * 把行程渲染为 A4 多页 PDF 行程单。
     *
     * <p>章节顺序：标题与概要 → 摘要 → 逐日行程（Day 标题 + 条目 + 描述/位置/贴士）→ 预算明细 → 实用贴士；
     * 可空字段统一显示 "-"，保证文档结构稳定。
     *
     * @param plan 行程规划 DTO（大模型生成结果，任何字段都可能为 null）
     * @return 完整 PDF 文件字节，可直接作为下载响应体
     * @throws IOException 找不到可用中文字体，或 PDF 写入失败
     */
    public byte[] export(TripPlan plan) throws IOException {
        // 字体加载可能打开若干 TrueTypeCollection，其句柄必须保活到 doc.save() 之后
        // （子集化保存时还要回读集合里的字形数据），收集到列表里由 finally 统一关闭，修复句柄泄漏
        List<Closeable> heldResources = new ArrayList<>();
        try (PDDocument doc = new PDDocument()) {
            PDFont font = loadChineseFont(doc, heldResources);
            try (Writer writer = new Writer(doc, font)) {
                writer.beginPage();

                writer.write(plan.title() == null ? "旅游行程单" : plan.title(), 20, true);
                writer.write(String.format("目的地: %s    天数: %s 天    人数: %s    预算: %s 元",
                        safe(plan.destination()), plan.days() == null ? "-" : plan.days(),
                        safe(plan.travelers()), plan.budgetEstimate() == null ? "-" : plan.budgetEstimate()),
                        11, false);
                writer.write("摘要: " + safe(plan.summary()), 11, false);
                writer.space(8);

                if (plan.dayPlans() != null) {
                    for (TripPlan.DayPlan day : plan.dayPlans()) {
                        if (day == null) {
                            continue;
                        }
                        writer.write(String.format("Day %s  %s", day.dayIndex() == null ? "" : day.dayIndex(),
                                safe(day.theme())), 14, true);
                        if (day.items() != null) {
                            for (TripPlan.Item item : day.items()) {
                                if (item == null) {
                                    continue;
                                }
                                writer.write(String.format("· [%s] %s  %s%s",
                                        safe(item.time()), safe(item.type()), safe(item.title()),
                                        item.cost() == null ? "" : String.format("（约 %s 元）", item.cost())),
                                        11, false);
                                if (item.description() != null && !item.description().isBlank()) {
                                    writer.write("  " + item.description(), 10, false);
                                }
                                if (item.location() != null && !item.location().isBlank()) {
                                    writer.write("  位置: " + item.location(), 10, false);
                                }
                                if (item.tip() != null && !item.tip().isBlank()) {
                                    writer.write("  贴士: " + item.tip(), 10, false);
                                }
                            }
                        }
                        writer.space(6);
                    }
                }

                if (plan.budgetBreakdown() != null) {
                    writer.write("预算明细", 14, true);
                    TripPlan.BudgetBreakdown b = plan.budgetBreakdown();
                    writer.write(String.format("住宿 %s 元 / 餐饮 %s 元 / 交通 %s 元 / 门票 %s 元 / 其他 %s 元",
                            fmt(b.accommodation()), fmt(b.food()), fmt(b.transport()),
                            fmt(b.tickets()), fmt(b.other())), 11, false);
                    writer.space(6);
                }

                if (plan.tips() != null && !plan.tips().isEmpty()) {
                    writer.write("实用贴士", 14, true);
                    for (String tip : plan.tips()) {
                        writer.write("· " + tip, 10, false);
                    }
                }

                if (Boolean.TRUE.equals(plan.degraded())) {
                    writer.space(6);
                    writer.write("生成异常提示", 14, true);
                    writer.write("本次行程生成未通过结构化校验，以下内容为兜底文本，请勿直接作为正式行程使用。", 10, false);
                }
                if (plan.warnings() != null && !plan.warnings().isEmpty()) {
                    writer.space(6);
                    writer.write("风险提示", 14, true);
                    for (String w : plan.warnings()) {
                        writer.write("· " + w, 10, false);
                    }
                }
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } finally {
            for (Closeable c : heldResources) {
                try {
                    c.close();
                } catch (IOException ignored) {
                    // 字体集合关闭失败不影响已生成的 PDF 字节
                }
            }
        }
    }

    private static String safe(String s) {
        return s == null ? "-" : s;
    }

    /**
     * 预算金额显示：截断为整数元（行程预算无需分位精度），null 显示 "-"。
     */
    private static String fmt(Double v) {
        return v == null ? "-" : String.valueOf(v.intValue());
    }

    /**
     * 中文字体加载（TTF/TTC 均支持），逐个候选尝试。
     *
     * <p>候选顺序体现部署优先级：自带字体保证任何环境（含无中文字体的 Docker 容器）输出一致；
     * 系统字体是未打包 simhei.ttf 时的本机回退。TTC 是字体集合，需经 TrueTypeCollection
     * 解析出单个 TrueTypeFont 才能嵌入；加载失败（文件损坏、格式不支持）静默换下一个候选。
     *
     * @param doc           目标 PDF 文档，字体生命周期随文档
     * @param heldResources 输出参数：加载成功、需保活到文档保存后再关闭的字体集合（由 export 的 finally 释放）
     * @throws IOException 三组候选全部不可用时抛出，提示在 src/main/resources/fonts/ 放置 simhei.ttf
     */
    private PDFont loadChineseFont(PDDocument doc, List<Closeable> heldResources) throws IOException {
        // 1) classpath 自带字体
        // 第三个参数 true = 子集嵌入：只把本篇文档实际用到的字形写进 PDF，
        // 整只黑体有几十 MB，子集化后通常只剩几十 KB。
        try (InputStream is = getClass().getResourceAsStream("/fonts/simhei.ttf")) {
            if (is != null) {
                return PDType0Font.load(doc, is, true);
            }
        } catch (Exception ignored) {
        }
        // 2) 系统字体候选
        // 列表为 TTF/TTC 混合：Windows 黑体/等线是纯 TTF，Linux 文泉驿与 macOS STHeiti 实为 TTC，
        // 下方按扩展名分流；路径覆盖三大平台最常见的中文无衬线字体。
        List<String> ttfCandidates = List.of(
                "C:/Windows/Fonts/simhei.ttf",
                "C:/Windows/Fonts/Deng.ttf",
                "/usr/share/fonts/wenquanyi/wqy-zenhei.ttc",
                "/usr/share/fonts/TTF/wqy-zenhei.ttc",
                "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
                "/System/Library/Fonts/STHeiti Light.ttc");
        for (String path : ttfCandidates) {
            File f = new File(path);
            if (f.exists()) {
                try {
                    if (path.endsWith(".ttc")) {
                        TrueTypeCollection ttc = null;
                        try {
                            ttc = new TrueTypeCollection(f);
                            PDFont loaded = PDType0Font.load(doc, firstFontOf(ttc), true);
                            heldResources.add(ttc);   // 保活到 export() finally，save 之后统一关闭
                            ttc = null;
                            return loaded;
                        } finally {
                            closeQuietly(ttc);        // 未走到成功返回就异常退出时立即释放，避免换候选时泄漏
                        }
                    } else {
                        // 纯 TTF 也改走 InputStream + 子集嵌入：原 (doc, File) 重载是全量嵌入，整只字体会整份塞进 PDF
                        try (InputStream in = new FileInputStream(f)) {
                            return PDType0Font.load(doc, in, true);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        // 3) 纯 TTC 兜底：微软雅黑/宋体/苹方/Noto CJK 都以 .ttc 形式分发，是前两组都落空时的最后希望。
        List<String> ttcCandidates = List.of(
                "C:/Windows/Fonts/msyh.ttc",
                "C:/Windows/Fonts/simsun.ttc",
                "/System/Library/Fonts/PingFang.ttc",
                "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
                "/usr/share/fonts/noto/NotoSansCJK-Regular.ttc",
                "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc");
        for (String path : ttcCandidates) {
            File f = new File(path);
            if (f.exists()) {
                try {
                    TrueTypeCollection ttc = null;
                    try {
                        ttc = new TrueTypeCollection(f);
                        PDFont loaded = PDType0Font.load(doc, firstFontOf(ttc), true);
                        heldResources.add(ttc);
                        ttc = null;
                        return loaded;
                    } finally {
                        closeQuietly(ttc);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        // 三组候选全部失败：宁可明确报错让运维补字体，也不生成一份中文全是空白的 PDF。
        throw new IOException("未找到可用的中文字体，请在 src/main/resources/fonts/ 下放置 simhei.ttf");
    }

    /**
     * TTC 字体集合取第一个可用字体。
     */
    private TrueTypeFont firstFontOf(TrueTypeCollection ttc) throws IOException {
        // processAllFonts 会遍历整个集合、没有提前终止机制，用单元素数组在 lambda 里捕获第一个字体
        // （lambda 要求外部局部变量 effectively final，数组引用不变而内容可变，是标准绕行写法）。
        final TrueTypeFont[] holder = new TrueTypeFont[1];
        ttc.processAllFonts(font -> {
            if (holder[0] == null) {
                holder[0] = font;
            }
        });
        if (holder[0] == null) {
            throw new IOException("TTC 字体集合为空");
        }
        return holder[0];
    }

    /**
     * 静默关闭（null 安全）：字体候选加载失败路径的句柄清理。
     */
    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * 简易分页写入器：自动换行与分页。
     */
    private class Writer implements Closeable {
        private final PDDocument doc;
        private final PDFont font;
        private PDPage page;
        private PDPageContentStream cs;
        private float y;

        Writer(PDDocument doc, PDFont font) {
            this.doc = doc;
            this.font = font;
        }

        void beginPage() throws IOException {
            page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            if (cs != null) {
                cs.close();
            }
            cs = new PDPageContentStream(doc, page);
            y = PDRectangle.A4.getHeight() - MARGIN;
        }

        @Override
        public void close() throws IOException {
            if (cs != null) {
                cs.close();
                cs = null;
            }
        }

        void space(float h) throws IOException {
            y -= h;
            ensureSpace();
        }

        /**
         * 写入段落：先按换行分段并清理 \t/控制字符及当前字体不可编码的字形，防止 showText 抛 IllegalArgumentException。
         */
        void write(String text, float size, boolean boldStyle) throws IOException {
            if (text == null || text.isBlank()) {
                return;
            }
            String[] paragraphs = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
            for (String para : paragraphs) {
                String sanitized = sanitizeForFont(para.replace("\t", "  "));
                if (sanitized.isBlank()) {
                    continue;
                }
                for (String line : wrap(sanitized, size)) {
                    ensureSpace();
                    cs.beginText();
                    cs.setFont(font, boldStyle ? size + 1 : size);
                    cs.newLineAtOffset(MARGIN, y);
                    cs.showText(line);
                    cs.endText();
                    y -= size * 1.5f;
                }
            }
        }

        private String sanitizeForFont(String raw) {
            String stripped = raw.replaceAll("[\\x{10000}-\\x{10FFFF}\\x{2190}-\\x{2BFF}\\x{FE00}-\\x{FE0F}\\x{200D}\\p{Cntrl}]", "");
            StringBuilder out = new StringBuilder(stripped.length());
            for (int i = 0; i < stripped.length(); i++) {
                char c = stripped.charAt(i);
                try {
                    font.encode(String.valueOf(c));
                    out.append(c);
                } catch (Exception ignored) {
                    // 跳过字体不支持的生僻字符，避免整份 PDF 导出崩溃
                }
            }
            return out.toString();
        }

        /**
         * 写入前检查：游标 y 已进入底部边距区则翻页。
         */
        private void ensureSpace() throws IOException {
            if (y < MARGIN) {
                beginPage();
            }
        }

        /**
         * 逐字符贪心换行：按字体真实字宽累计行宽，超过 USABLE_WIDTH 即断行。
         * 中文可在任意字间断行，无需分词。
         */
        private List<String> wrap(String text, float size) {
            java.util.List<String> lines = new java.util.ArrayList<>();
            StringBuilder line = new StringBuilder();
            float width = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                float charWidth;
                try {
                    // TrueType 以 1000 设计单位描述一个 em 的字宽，/1000*size 换算为当前字号下的磅值。
                    charWidth = font.getStringWidth(String.valueOf(c)) * size / 1000f;
                } catch (Exception e) {
                    // 字体缺该字形时按码位估算：0x2E80 起为 CJK 部首/汉字区，视为全角（1em）；其余按半角（0.5em）。
                    charWidth = c > 0x2E80 ? size : size / 2;
                }
                if (charWidth > USABLE_WIDTH) {
                    // 异常字宽保护：个别字体对生僻字符返回荒谬宽度，兜底为全角，避免整段逐字断行。
                    charWidth = size;
                }
                if (width + charWidth > USABLE_WIDTH) {
                    lines.add(line.toString());
                    line.setLength(0);
                    width = 0;
                }
                line.append(c);
                width += charWidth;
            }
            if (!line.isEmpty()) {
                lines.add(line.toString());
            }
            return lines;
        }
    }
}
