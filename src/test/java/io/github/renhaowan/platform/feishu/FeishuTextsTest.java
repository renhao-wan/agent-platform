package io.github.renhaowan.platform.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FeishuTextsTest {

    @Test
    void truncatesByUtf8BytesWithoutBreakingChineseCharacters() {
        String text = "你好世界你好世界";
        String truncated = FeishuTexts.truncateUtf8(text, 20);
        assertThat(truncated.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(20);
        assertThat(truncated).startsWith("你好世界");
    }

    @Test
    void appendsMarkerWhenTruncated() {
        String text = "a".repeat(200);
        String truncated = FeishuTexts.truncateUtf8(text, 80);
        assertThat(truncated.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(80);
        assertThat(truncated).endsWith("已截断）");
    }

    @Test
    void shortTextIsUnchanged() {
        assertThat(FeishuTexts.truncateUtf8("短文本", 80)).isEqualTo("短文本");
        assertThat(FeishuTexts.truncateUtf8(null, 80)).isEmpty();
    }

    @Test
    void oneLineCollapsesWhitespaceAndTruncates() {
        assertThat(FeishuTexts.oneLine("a\n b   c", 20)).isEqualTo("a b c");
        assertThat(FeishuTexts.oneLine("abcdef", 3)).isEqualTo("abc…");
    }

    @Test
    void truncatesFromHeadKeepingNewestContent() {
        String text = "第一条\n第二条\n第三条\n第四条\n第五条";
        String out = FeishuTexts.truncateUtf8FromHead(text, 40);

        assertThat(out).contains("第五条");
        assertThat(out).contains("更早内容已省略");
        assertThat(out.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(40);
        assertThat(FeishuTexts.truncateUtf8FromHead("短文本", 100)).isEqualTo("短文本");
    }

    @Test
    void splitUtf8ReturnsShownPrefixWithMarkerAndRemainder() {
        String text = "中文答案".repeat(20);
        FeishuTexts.Split split = FeishuTexts.splitUtf8(text, 60, "\n…后续");

        assertThat(split.shown()).endsWith("\n…后续");
        assertThat(split.shown().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(60);
        String prefix = split.shown().substring(0, split.shown().length() - "\n…后续".length());
        assertThat(prefix + split.remainder()).isEqualTo(text);
        assertThat(FeishuTexts.splitUtf8("短", 60, "\n…后续").remainder()).isEmpty();
    }

    @Test
    void chunksUtf8RespectsByteBudget() {
        String text = "中文".repeat(20);
        java.util.List<String> chunks = FeishuTexts.chunksUtf8(text, 10);

        assertThat(String.join("", chunks)).isEqualTo(text);
        for (String chunk : chunks) {
            assertThat(chunk.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(10);
        }
    }
}
