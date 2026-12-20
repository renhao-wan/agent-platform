package io.github.renhaowan.platform.common;

/**
 * 管理端列表筛选关键字的小工具：统一去空白与大小写不敏感的 LIKE 模式。
 */
public final class QueryKeywords {

    private QueryKeywords() {
    }

    public static String normalized(String keyword) {
        return keyword == null ? "" : keyword.strip();
    }

    /** PostgreSQL LOWER(col) LIKE 使用的模式串。 */
    public static String likePattern(String normalizedLowerKeyword) {
        return "%" + normalizedLowerKeyword.toLowerCase() + "%";
    }

    /** 解析可能带 # 前缀的纯数字 ID；非数字返回 null。 */
    public static Long parseId(String value) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        if (text.startsWith("#")) {
            text = text.substring(1);
        }
        if (text.isEmpty() || text.length() > 18 || !text.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return Long.parseLong(text);
    }

    public static long countOf(Long count) {
        return count == null ? 0L : count;
    }
}
