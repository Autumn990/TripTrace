package com.travel.planner.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 攻略知识库检索服务（PGVector 向量相似度检索 + 严格目的地校验 + 去重重排）。
 * <p>
 * 当用户提问指向知识库未收录的目的地（例如"去日本"、"去大理"，而知识库仅收录杭州/北京等攻略）时，
 * 严格返回空结果交由联网搜索与大模型补充规划，防止把无关城市攻略强行拼进提示词。
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    /** 统一城市词典（与 IngestionService 共享，避免双份硬编码不同步）。 */
    public static final List<String> KNOWN_CITIES = List.of(
            "北京", "杭州", "成都", "西安", "厦门", "重庆", "上海", "广州", "深圳",
            "南京", "苏州", "三亚", "丽江", "大理", "青岛", "武汉", "长沙", "桂林",
            "拉萨", "昆明", "天津", "哈尔滨", "沈阳", "大连", "珠海", "洛阳", "黄山", "张家界"
    );

    private static final List<String> NON_KB_PLACE_HINTS = List.of(
            "日本", "东京", "大阪", "京都", "北海道", "冲绳", "奈良", "札幌",
            "韩国", "首尔", "釜山", "济州", "泰国", "曼谷", "清迈", "普吉",
            "新加坡", "马来西亚", "吉隆坡", "越南", "印尼", "巴厘岛",
            "欧洲", "法国", "巴黎", "英国", "伦敦", "德国", "意大利", "罗马", "瑞士", "西班牙",
            "美国", "纽约", "洛杉矶", "澳大利亚", "悉尼", "新西兰",
            "香港", "澳门", "台湾", "台北", "新疆", "西藏", "云南", "海南", "内蒙古"
    );

    private static final Pattern PLACE_CLAUSE = Pattern.compile("(?:去|到|想游|游玩|游览|前往|想去)([\\u4e00-\\u9fa5]{2,4})");
    private static final Set<String> PLACE_STOPWORDS = Set.of(
            "旅游", "游玩", "自由行", "攻略", "规划", "行程", "天气", "附近", "那里", "哪里",
            "看看", "玩玩", "地方", "吃火", "吃美", "海边", "度假", "逛逛", "散心", "拍照", "打卡"
    );

    private final VectorStore vectorStore;
    private final int topK;
    private final double similarityThreshold;

    public RagService(VectorStore vectorStore,
                      @Value("${travel.rag.top-k:4}") int topK,
                      @Value("${travel.rag.similarity-threshold:0.66}") double similarityThreshold) {
        this.vectorStore = vectorStore;
        this.topK = topK;
        this.similarityThreshold = Math.max(0.5, similarityThreshold);
    }

    /** 兼容旧调用：自动从 query 推断目的地后检索并拼装上下文。 */
    public String retrieveContext(String query, int maxCharsPerDoc) {
        return retrieveContext(query, maxCharsPerDoc, inferPlaceHint(query));
    }

    /**
     * 按向量相似度 + 目的地严格过滤检索；无匹配或异常时返回空串。
     */
    public String retrieveContext(String query, int maxCharsPerDoc, String cityHint) {
        try {
            String targetPlace = normalizePlaceHint(cityHint);
            if (targetPlace.isEmpty()) {
                targetPlace = inferPlaceHint(query);
            }
            List<Document> docs = searchHybrid(query, targetPlace);
            if (docs.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < docs.size(); i++) {
                Document doc = docs.get(i);
                String source = String.valueOf(doc.getMetadata().getOrDefault("source", "内置攻略"));
                String text = doc.getText() == null ? "" : doc.getText().trim();
                if (text.length() > maxCharsPerDoc) {
                    text = text.substring(0, maxCharsPerDoc) + "...";
                }
                if (i > 0) {
                    sb.append("\n\n");
                }
                sb.append("[参考 ").append(i + 1).append(" · ").append(source).append("]\n").append(text);
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("RAG 检索失败，已降级为空上下文: {}", e.toString());
            return "";
        }
    }

    /** 原始检索：严格目的地过滤 + 向量相似度门控 + 关键词重排。 */
    public List<Document> search(String query) {
        return searchHybrid(query, inferPlaceHint(query));
    }

    private List<Document> searchHybrid(String query, String targetPlace) {
        int fetchK = Math.max(topK * 2, 6);
        List<Document> candidates = List.of();
        double effectiveThreshold = targetPlace.isEmpty()
                ? Math.max(similarityThreshold, 0.66)
                : Math.min(similarityThreshold, 0.62);

        // 1. 若命中了已知元数据城市标签，先在对应城市元数据中做向量检索
        boolean isKnownDbCity = KNOWN_CITIES.contains(targetPlace);
        if (isKnownDbCity) {
            try {
                SearchRequest cityReq = SearchRequest.builder()
                        .query(query)
                        .topK(fetchK)
                        .similarityThreshold(effectiveThreshold)
                        .filterExpression("city == '" + targetPlace.replace("'", "") + "'")
                        .build();
                List<Document> filtered = vectorStore.similaritySearch(cityReq);
                if (filtered != null && !filtered.isEmpty()) {
                    candidates = filtered;
                }
            } catch (Exception e) {
                log.debug("按城市过滤检索失败: {}", e.getMessage());
            }
        }

        // 2. 若未做城市元数据过滤（非内置城市列表名或未指定城市），做全库高阈值向量检索，但随后严格核验目的地一致性
        if (candidates.isEmpty()) {
            SearchRequest req = SearchRequest.builder()
                    .query(query)
                    .topK(fetchK)
                    .similarityThreshold(effectiveThreshold)
                    .build();
            List<Document> all = vectorStore.similaritySearch(req);
            candidates = all == null ? List.of() : all;
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        // 3. 严格相关性门控与去重：
        // - 若用户指定了明确目的地（如 "日本"、"东京"、"大理"），文档必须真正包含该目的地词条（city/source/text 至少命中其一），
        //   绝不允许将杭州/厦门等无关城市的攻略误召回！
        // - 若无明确目的地词，确保向量分达到阈值且与关键词有基本语义关联。
        List<String> keywords = extractKeywords(query);
        Set<String> seenFingerprints = new HashSet<>();
        List<ScoredDoc> scored = new ArrayList<>(candidates.size());

        for (int i = 0; i < candidates.size(); i++) {
            Document doc = candidates.get(i);
            Double sim = extractSimilarity(doc);
            if (sim != null && sim < effectiveThreshold) {
                continue;
            }
            String text = doc.getText() == null ? "" : doc.getText().trim();
            String source = String.valueOf(doc.getMetadata().getOrDefault("source", ""));
            String docCity = String.valueOf(doc.getMetadata().getOrDefault("city", ""));

            if (!targetPlace.isEmpty()) {
                boolean matchesTarget = targetPlace.equals(docCity)
                        || source.contains(targetPlace)
                        || text.contains(targetPlace);
                if (!matchesTarget) {
                    continue;
                }
            } else {
                // 无具体目的地时，如果向量分数偏低（< 0.72）且完全未命中任何查询关键词，视作未命中
                boolean hasKwHit = keywords.stream().anyMatch(kw -> text.contains(kw) || source.contains(kw));
                if (!hasKwHit && (sim == null || sim < 0.72)) {
                    continue;
                }
            }

            String fp = source + "|" + (text.length() > 60 ? text.substring(0, 60) : text);
            if (!seenFingerprints.add(fp)) {
                continue;
            }

            double baseScore = sim != null ? sim : (1.0 / (10.0 + i));
            double kwBonus = 0.0;
            for (String kw : keywords) {
                if (text.contains(kw) || source.contains(kw)) {
                    kwBonus += 0.04;
                }
            }
            double cityBonus = (!targetPlace.isEmpty() && (targetPlace.equals(docCity) || source.contains(targetPlace)))
                    ? 0.10 : 0.0;
            scored.add(new ScoredDoc(doc, baseScore + kwBonus + cityBonus));
        }

        return scored.stream()
                .sorted(Comparator.comparingDouble(ScoredDoc::score).reversed())
                .limit(topK)
                .map(ScoredDoc::doc)
                .toList();
    }

    private Double extractSimilarity(Document doc) {
        if (doc.getScore() != null) {
            return doc.getScore();
        }
        Object distObj = doc.getMetadata().get("distance");
        if (distObj instanceof Number num) {
            return 1.0 - num.doubleValue();
        }
        return null;
    }

    private record ScoredDoc(Document doc, double score) {
    }

    /** 公开目的地提示提取，供测试与外部服务复用。 */
    public static String inferPlaceHint(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        for (String city : KNOWN_CITIES) {
            if (query.contains(city)) {
                return city;
            }
        }
        for (String hint : NON_KB_PLACE_HINTS) {
            if (query.contains(hint)) {
                return hint;
            }
        }
        Matcher m = PLACE_CLAUSE.matcher(query);
        if (m.find()) {
            String p = m.group(1)
                    .replaceAll("(旅游|游玩|攻略|自由行|规划|几天|三日游|两日游|玩|吃|喝|看|逛)$", "")
                    .trim();
            if (p.length() >= 2 && !PLACE_STOPWORDS.contains(p)
                    && !p.startsWith("吃") && !p.startsWith("喝") && !p.startsWith("买") && !p.startsWith("找")) {
                return p;
            }
        }
        return "";
    }

    private static String normalizePlaceHint(String hint) {
        if (hint == null || hint.isBlank()) {
            return "";
        }
        String trimmed = hint.trim();
        for (String city : KNOWN_CITIES) {
            if (trimmed.contains(city)) {
                return city;
            }
        }
        for (String place : NON_KB_PLACE_HINTS) {
            if (trimmed.contains(place)) {
                return place;
            }
        }
        return trimmed.length() <= 12 ? trimmed : "";
    }

    private List<String> extractKeywords(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String[] parts = query.split("[\\s,，、。？！?!；;]+");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            String t = p.trim();
            if (t.length() >= 2 && t.length() <= 10) {
                out.add(t);
            }
        }
        return out;
    }
}
