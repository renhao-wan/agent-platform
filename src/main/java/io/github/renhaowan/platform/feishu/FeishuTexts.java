package io.github.renhaowan.platform.feishu;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 飞书卡片/消息文本工具。 */
public final class FeishuTexts {

    private static final String TRUNCATED_MARKER = "\n…（内容过长，已截断）";
    private static final String HEAD_TRUNCATED_MARKER = "\n…（更早内容已省略）";

    private FeishuTexts() {
    }

    /** 按 UTF-8 字节从头部省略、保留尾部最新内容（卡片状态区需要看到当前进度）。 */
    public static String truncateUtf8FromHead(String text, int maxBytes) {
        if (text == null || text.isEmpty() || maxBytes <= 0) {
            return "";
        }
        if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return text;
        }
        int markerBytes = HEAD_TRUNCATED_MARKER.getBytes(StandardCharsets.UTF_8).length;
        if (maxBytes <= markerBytes) {
            return truncateTailRaw(text, maxBytes);
        }
        return HEAD_TRUNCATED_MARKER + truncateTailRaw(text, maxBytes - markerBytes);
    }

    private static String truncateTailRaw(String text, int maxBytes) {
        int end = text.length();
        int used = 0;
        while (end > 0) {
            int codePoint = text.codePointBefore(end);
            int bytes = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
            if (used + bytes > maxBytes) {
                break;
            }
            used += bytes;
            end -= Character.charCount(codePoint);
        }
        return text.substring(end);
    }

    /** 按 UTF-8 字节截断，避免中文 3 字节字符导致卡片体积超过 30KB 上限。 */
    public static String truncateUtf8(String text, int maxBytes) {
        if (text == null || text.isEmpty() || maxBytes <= 0) {
            return "";
        }
        if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return text;
        }
        int markerBytes = TRUNCATED_MARKER.getBytes(StandardCharsets.UTF_8).length;
        if (maxBytes <= markerBytes) {
            return truncateRaw(text, maxBytes);
        }
        return truncateRaw(text, maxBytes - markerBytes) + TRUNCATED_MARKER;
    }

    private static String truncateRaw(String text, int maxBytes) {
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            String chars = new String(Character.toChars(codePoint));
            int bytes = chars.getBytes(StandardCharsets.UTF_8).length;
            if (used + bytes > maxBytes) {
                break;
            }
            out.append(chars);
            used += bytes;
            i += Character.charCount(codePoint);
        }
        return out.toString();
    }

    /** 把文本压成单行摘要（卡片状态区用）。 */
    public static String oneLine(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        if (maxChars <= 0 || flat.length() <= maxChars) {
            return flat;
        }
        return flat.substring(0, maxChars) + "…";
    }

    public record Split(String shown, String remainder) {
    }

    /** 按 UTF-8 字节预算把文本拆成「卡片展示前缀 + 标记」与「剩余原文」，在完整字符边界切分。 */
    public static Split splitUtf8(String text, int maxBytes, String marker) {
        if (text == null || text.isEmpty()) {
            return new Split("", "");
        }
        if (maxBytes <= 0) {
            return new Split("", text);
        }
        if (text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return new Split(text, "");
        }
        String m = marker == null ? "" : marker;
        int markerBytes = m.getBytes(StandardCharsets.UTF_8).length;
        int budget = Math.max(0, maxBytes - markerBytes);
        String prefix = truncateRaw(text, budget);
        return new Split(prefix + m, text.substring(prefix.length()));
    }

    /** 按 UTF-8 字节预算分块（补发长回答的纯文本消息用）。 */
    public static List<String> chunksUtf8(String text, int maxBytes) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        int max = Math.max(1, maxBytes);
        String rest = text;
        while (!rest.isEmpty()) {
            String chunk = truncateRaw(rest, max);
            if (chunk.isEmpty()) {
                chunk = rest.substring(0, Character.charCount(rest.codePointAt(0)));
            }
            chunks.add(chunk);
            rest = rest.substring(chunk.length());
        }
        return chunks;
    }
}
