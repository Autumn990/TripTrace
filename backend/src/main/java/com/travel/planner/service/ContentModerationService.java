package com.travel.planner.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 集中维护高/中风险敏感词表，用于社区发布事前拦截与后台只读风险扫描。 */
@Service
public class ContentModerationService {

    public static final List<String> HIGH_RISK_WORDS = List.of(
            "赌博", "博彩", "网赌", "六合彩", "色情", "招嫖", "卖淫", "毒品", "冰毒", "大麻", "摇头丸",
            "枪支", "弹药", "炸药", "管制刀具", "暴恐", "恐怖袭击", "邪教", "自杀教学", "反动",
            "诈骗", "电信诈骗", "洗钱", "跑分", "刷单", "套现", "非法集资", "传销", "假币", "假证",
            "代开发票", "办假证", "窃听器", "迷药", "外挂", "违禁品", "黑产", "买卖个人信息", "偷拍"
    );

    public static final List<String> MEDIUM_RISK_WORDS = List.of(
            "加微信", "微信号", "加V", "加QQ", "私聊转账", "代购", "低价票", "内部票", "黄牛", "倒票",
            "返现", "引流", "兼职日结", "零团费", "黑导游", "免费领", "广告", "刷好评", "水军",
            "人肉搜索", "曝光隐私", "辱骂", "造谣"
    );

    public List<String> findHighRiskHits(String... texts) {
        return findHits(HIGH_RISK_WORDS, texts);
    }

    public List<String> findMediumRiskHits(String... texts) {
        return findHits(MEDIUM_RISK_WORDS, texts);
    }

    public void assertNoHighRisk(String... texts) {
        List<String> hits = findHighRiskHits(texts);
        if (!hits.isEmpty()) {
            throw new IllegalArgumentException("内容包含违规词汇（" + String.join("、", hits) + "），请修改后再提交");
        }
    }

    private static List<String> findHits(List<String> words, String... texts) {
        if (texts == null || texts.length == 0) {
            return List.of();
        }
        StringBuilder sb = new StringBuilder();
        for (String t : texts) {
            if (t != null && !t.isBlank()) {
                sb.append(' ').append(t.toLowerCase(Locale.ROOT));
            }
        }
        String joined = sb.toString();
        if (joined.isBlank()) {
            return List.of();
        }
        Set<String> hits = new LinkedHashSet<>();
        for (String w : words) {
            if (joined.contains(w.toLowerCase(Locale.ROOT))) {
                hits.add(w);
            }
        }
        return new ArrayList<>(hits);
    }
}
