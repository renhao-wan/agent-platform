package io.github.renhaowan.platform.agent.tool.impl;

import io.github.renhaowan.platform.agent.tool.ToolDescriptor;
import io.github.renhaowan.platform.agent.tool.ToolSelectionStrategy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 本地词面选择策略：对统一工具描述做触发关键词与名称/描述词面匹配。
 * 当前由内置工具策略单独使用（未命中返回空集、不回落全量）；
 * 业务工具若需要本地兜底，也可复用同一策略作为责任链节点。
 */
@Slf4j
@Component
public class LexicalToolSelector implements ToolSelectionStrategy {

    private static final Pattern TOKEN = Pattern.compile("[a-z0-9]+|[\\u4e00-\\u9fa5]+");
    private static final double KEYWORD_WEIGHT = 4.0;
    private static final double LATIN_WEIGHT = 2.0;
    private static final double CHINESE_BIGRAM_WEIGHT = 1.0;
    private static final double MIN_SCORE = 1.0;

    /** 跨工具高频的通用问句词，避免把“查看/当前/用户”当成命中依据。 */
    private static final Set<String> STOP_TOKENS = Set.of(
            "查询", "查看", "当前", "用户", "我的", "什么", "怎么", "可以", "一下",
            "帮我", "是否", "哪些", "多少", "有没", "没有", "这个", "那个", "一个",
            "信息", "情况", "平台", "业务");

    @Override
    public List<ToolDescriptor> select(String userText, List<ToolDescriptor> candidates) {
        if (userText == null || userText.isBlank() || candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String normalized = userText.toLowerCase(Locale.ROOT);
        Set<String> queryTokens = tokens(userText);
        List<Scored> scored = new ArrayList<>();
        for (ToolDescriptor tool : candidates) {
            double score = score(normalized, queryTokens, tool);
            if (score >= MIN_SCORE) {
                scored.add(new Scored(tool, score));
            }
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(s -> s.tool().name()));
        if (scored.isEmpty()) {
            return List.of();
        }
        log.debug("lexical tool routing: {} -> {}", candidates.size(), scored.size());
        return scored.stream().map(Scored::tool).toList();
    }

    private double score(String normalizedText, Set<String> queryTokens, ToolDescriptor tool) {
        double score = 0;
        for (String keyword : tool.triggerKeywords()) {
            if (keyword != null && !keyword.isBlank()
                    && normalizedText.contains(keyword.toLowerCase(Locale.ROOT))) {
                score += KEYWORD_WEIGHT;
            }
        }
        Set<String> documentTokens = tokens(splitCamelCase(tool.name()) + " " + tool.description());
        for (String token : queryTokens) {
            if (documentTokens.contains(token)) {
                score += token.matches("[a-z0-9]+") ? LATIN_WEIGHT : CHINESE_BIGRAM_WEIGHT;
            }
        }
        return score;
    }

    private static Set<String> tokens(String text) {
        Set<String> result = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        Matcher matcher = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String part = matcher.group();
            if (part.matches("[a-z0-9]+")) {
                if (part.length() >= 2) {
                    result.add(part);
                }
                continue;
            }
            for (int i = 0; i + 1 < part.length(); i++) {
                String bigram = part.substring(i, i + 2);
                if (!STOP_TOKENS.contains(bigram)) {
                    result.add(bigram);
                }
            }
        }
        return result;
    }

    private static String splitCamelCase(String name) {
        return name == null ? "" : name.replaceAll("([a-z0-9])([A-Z])", "$1 $2");
    }

    private record Scored(ToolDescriptor tool, double score) {
    }
}
