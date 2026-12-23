package io.github.renhaowan.platform.common;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 工具触发关键词的统一解析：契约中用逗号/中文逗号/换行分隔的可选文本。 */
public final class ToolKeywords {

    private ToolKeywords() {
    }

    public static List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : raw.split("[,，\\n]")) {
            String keyword = part.strip();
            if (!keyword.isEmpty()) {
                result.add(keyword);
            }
        }
        return List.copyOf(result);
    }

    public static String normalize(String raw) {
        List<String> keywords = parse(raw);
        return keywords.isEmpty() ? null : String.join(",", keywords);
    }

    public static List<String> sortedDistinct(Iterable<String> keywords) {
        Set<String> result = new LinkedHashSet<>();
        if (keywords != null) {
            for (String keyword : keywords) {
                if (keyword != null && !keyword.isBlank()) {
                    result.add(keyword.strip());
                }
            }
        }
        List<String> list = new ArrayList<>(result);
        list.sort(String::compareTo);
        return List.copyOf(list);
    }
}
