package io.github.renhaowan.platform.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 轻量 JSON 路径读取：按点路径读取字符串或数字，支持 {@code $.a.b} 与 {@code items[0].name}。 */
public final class JsonPathReader {

    private static final Pattern ARRAY_INDEX = Pattern.compile("\\[(\\d+)]");

    private JsonPathReader() {
    }

    public static String readText(JsonNode root, String path) {
        if (root == null || path == null) {
            return null;
        }
        String normalized = path.trim();
        if (normalized.startsWith("$")) {
            normalized = normalized.substring(1);
        }
        if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        JsonNode node = root;
        if (!normalized.isEmpty()) {
            for (String segment : normalized.split("\\.", -1)) {
                if (node == null || segment.isEmpty()) {
                    return null;
                }
                int bracket = segment.indexOf('[');
                String field = bracket >= 0 ? segment.substring(0, bracket) : segment;
                if (!field.isEmpty()) {
                    node = node.get(field);
                    if (node == null) {
                        return null;
                    }
                }
                if (bracket >= 0) {
                    String rest = segment.substring(bracket);
                    Matcher matcher = ARRAY_INDEX.matcher(rest);
                    int consumed = 0;
                    while (matcher.find()) {
                        if (matcher.start() != consumed) {
                            return null;
                        }
                        consumed = matcher.end();
                        int index;
                        try {
                            index = Integer.parseInt(matcher.group(1));
                        } catch (NumberFormatException e) {
                            return null;
                        }
                        if (node == null || !node.isArray() || index < 0 || index >= node.size()) {
                            return null;
                        }
                        node = node.get(index);
                    }
                    if (consumed != rest.length()) {
                        return null;
                    }
                }
            }
        }
        if (node == null || node.isNull() || (!node.isTextual() && !node.isNumber())) {
            return null;
        }
        String text = node.asText();
        return text == null || text.isBlank() ? null : text;
    }
}
